package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ConfiguredFieldContentSafetyScannerTest {

    @Test
    void preproductionUploadsCannotStartWithoutClamAvMode() {
        FieldUploadScannerProperties properties = new FieldUploadScannerProperties();
        properties.setEnabled(true);
        properties.setScannerMode("STRUCTURAL");
        properties.getClamav().setEnabled(true);
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("preprod");

        assertThatThrownBy(() -> new ConfiguredFieldContentSafetyScanner(properties, environment))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("scanner-mode=CLAMAV");
    }

    @Test
    void fixedMiniappPreproductionProfileAlsoRequiresClamAv() {
        FieldUploadScannerProperties properties = new FieldUploadScannerProperties();
        properties.setEnabled(true);
        properties.setScannerMode("STRUCTURAL");
        properties.getClamav().setEnabled(true);
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("miniapp-preprod");

        assertThatThrownBy(() -> new ConfiguredFieldContentSafetyScanner(properties, environment))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("scanner-mode=CLAMAV");
    }

    @Test
    void structuralModeIncludesFullImageStructureValidation() throws Exception {
        byte[] disguised = new byte[]{
            (byte) 0xff, (byte) 0xd8, (byte) 0xff, 'n', 'o', 't', '-', 'j', 'p', 'e', 'g'
        };
        FieldUploadScannerProperties properties = new FieldUploadScannerProperties();
        properties.setScannerMode("STRUCTURAL");
        ConfiguredFieldContentSafetyScanner scanner =
            new ConfiguredFieldContentSafetyScanner(properties, new MockEnvironment());

        FieldContentSafetyScanner.ScanResult result = scanner.scan(
            new ByteArrayInputStream(disguised),
            "disguised.jpg",
            "image/jpeg",
            (long) disguised.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
        assertThat(result.code()).isEqualTo("FIELD_UPLOAD_FILE_STRUCTURE_INVALID");
    }

    @Test
    void productionUploadsStartAndUseLocalStructuralScanWhenClamAvIsDisabledByDefault() throws Exception {
        byte[] disguised = new byte[]{
            (byte) 0xff, (byte) 0xd8, (byte) 0xff, 'n', 'o', 't', '-', 'j', 'p', 'e', 'g'
        };
        FieldUploadScannerProperties properties = new FieldUploadScannerProperties();
        properties.setEnabled(true);
        properties.setScannerMode("CLAMAV");
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("production");

        ConfiguredFieldContentSafetyScanner scanner =
            new ConfiguredFieldContentSafetyScanner(properties, environment);

        FieldContentSafetyScanner.ScanResult result = scanner.scan(
            new ByteArrayInputStream(disguised),
            "disguised.jpg",
            "image/jpeg",
            (long) disguised.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
        assertThat(result.code()).isEqualTo("FIELD_UPLOAD_FILE_STRUCTURE_INVALID");
    }
}
