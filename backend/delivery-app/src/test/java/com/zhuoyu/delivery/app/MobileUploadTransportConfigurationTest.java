package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MobileUploadTransportConfigurationTest {

    @Test
    void permitsOneHundredMegabytePdfAndExposesFailClosedScannerSettings()
        throws IOException {
        String yaml;
        try (var input = getClass().getResourceAsStream("/application.yml")) {
            assertThat(input).isNotNull();
            yaml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(yaml)
            .contains("max-file-size: ${DELIVERY_HTTP_MAX_FILE_SIZE:100MB}")
            .contains("max-request-size: ${DELIVERY_HTTP_MAX_REQUEST_SIZE:105MB}")
            .contains(
                "scanner-mode: ${DELIVERY_MOBILE_UPLOAD_SCANNER_MODE:STRUCTURAL}"
            )
            .contains(
                "require-external-scanner: "
                    + "${DELIVERY_MOBILE_UPLOAD_REQUIRE_EXTERNAL_SCANNER:false}"
            )
            .contains("host: ${DELIVERY_CLAMAV_HOST:127.0.0.1}")
            .contains("port: ${DELIVERY_CLAMAV_PORT:3310}");
    }
}
