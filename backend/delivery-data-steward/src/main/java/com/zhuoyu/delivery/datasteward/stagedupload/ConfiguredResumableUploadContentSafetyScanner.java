package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.fieldupload.ClamAvFieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Streams an already composed MinIO object directly to ClamAV without a local replay file. */
@Component
public class ConfiguredResumableUploadContentSafetyScanner implements ResumableUploadContentSafetyScanner {

    private static final int DRAIN_BUFFER_BYTES = 64 * 1024;

    private final boolean clamAvEnabled;
    private final String scannerMode;
    private final FieldContentSafetyScanner clamAv;

    public ConfiguredResumableUploadContentSafetyScanner(FieldUploadScannerProperties properties) {
        FieldUploadScannerProperties.ClamAv configuration = properties.getClamav();
        clamAvEnabled = configuration.isEnabled();
        scannerMode = properties.getScannerMode() == null
            ? ""
            : properties.getScannerMode().trim().toUpperCase(Locale.ROOT);
        clamAv = new ClamAvFieldContentSafetyScanner(
            configuration.getHost(),
            configuration.getPort(),
            configuration.getConnectTimeoutMillis(),
            configuration.getReadTimeoutMillis()
        );
    }

    @Override
    public boolean isScanBypassed() {
        return !clamAvEnabled;
    }

    @Override
    public ScanResult scan(InputStream input, String fileName, String contentType, long sizeBytes) throws IOException {
        if (!clamAvEnabled) {
            byte[] buffer = new byte[DRAIN_BUFFER_BYTES];
            while (input.read(buffer) != -1) {
                // Drain fully so DigestInputStream callers still verify exact EOF and SHA-256.
            }
            return ScanResult.safe();
        }
        if (!"CLAMAV".equals(scannerMode)) {
            return ScanResult.unavailable("上传恶意内容检查尚未配置为 ClamAV");
        }
        return clamAv.scan(input, fileName, contentType, sizeBytes);
    }
}
