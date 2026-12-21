package com.zhuoyu.delivery.datasteward.fieldupload;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public final class ConfiguredFieldContentSafetyScanner implements FieldContentSafetyScanner {

    private final boolean clamAvEnabled;
    private final String mode;
    private final FieldContentSafetyScanner structuralScanner;
    private final FieldContentSafetyScanner clamAvScanner;

    public ConfiguredFieldContentSafetyScanner(
        FieldUploadScannerProperties properties,
        Environment environment
    ) {
        FieldUploadScannerProperties.ClamAv clamAv = properties.getClamav();
        clamAvEnabled = clamAv.isEnabled();
        mode = properties.getScannerMode() == null
            ? "STRUCTURAL"
            : properties.getScannerMode().trim().toUpperCase(Locale.ROOT);
        boolean releaseProfile = environment.acceptsProfiles(
            Profiles.of("miniapp-preprod", "preprod", "preproduction", "prod", "production")
        );
        if (clamAvEnabled
            && (properties.isRequireExternalScanner() || (releaseProfile && properties.isEnabled()))
            && !"CLAMAV".equals(mode)) {
            throw new IllegalStateException(
                "Enabled release uploads require delivery.mobile.upload.scanner-mode=CLAMAV"
            );
        }

        structuralScanner = new SequentialFieldContentSafetyScanner(
            new FileStructureSafetyScanner(),
            new StreamingSignatureSafetyScanner(),
            properties.getTemporaryDirectory()
        );
        FieldContentSafetyScanner externalScanner = new ClamAvFieldContentSafetyScanner(
            clamAv.getHost(),
            clamAv.getPort(),
            clamAv.getConnectTimeoutMillis(),
            clamAv.getReadTimeoutMillis()
        );
        clamAvScanner = new SequentialFieldContentSafetyScanner(
            structuralScanner,
            externalScanner,
            properties.getTemporaryDirectory()
        );
    }

    @Override
    public ScanResult scan(InputStream input, String fileName, String contentType, Long sizeBytes)
        throws IOException {
        return switch (mode) {
            case "STRUCTURAL" -> structuralScanner.scan(input, fileName, contentType, sizeBytes);
            case "CLAMAV" -> (clamAvEnabled ? clamAvScanner : structuralScanner)
                .scan(input, fileName, contentType, sizeBytes);
            default -> ScanResult.unavailable("未配置可信的上传安全检查模式");
        };
    }
}
