package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.Decision;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import org.junit.jupiter.api.Test;

class ConfiguredResumableUploadContentSafetyScannerTest {

    @Test
    void bypassesClamAvByDefaultEvenWhenScannerModeIsClamAvAndDrainsStreamCompletely() throws Exception {
        int closedPort;
        try (ServerSocket unused = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = unused.getLocalPort();
        }
        FieldUploadScannerProperties properties = new FieldUploadScannerProperties();
        properties.setScannerMode("CLAMAV");
        properties.getClamav().setPort(closedPort);

        var scanner = new ConfiguredResumableUploadContentSafetyScanner(properties);
        assertThat(scanner.isScanBypassed()).isTrue();

        byte[] payload = "drain-me-fully".repeat(10_000).getBytes();
        var stream = new ByteArrayInputStream(payload);
        var result = scanner.scan(stream, "model.ifc", "application/ifc", payload.length);

        assertThat(result.decision()).isEqualTo(Decision.SAFE);
        assertThat(stream.available()).isZero();
    }

    @Test
    void failsClosedWhenClamAvIsExplicitlyEnabledWithoutClamAvMode() throws Exception {
        FieldUploadScannerProperties properties = new FieldUploadScannerProperties();
        properties.setScannerMode("STRUCTURAL");
        properties.getClamav().setEnabled(true);

        var scanner = new ConfiguredResumableUploadContentSafetyScanner(properties);
        assertThat(scanner.isScanBypassed()).isFalse();

        var result = scanner.scan(new ByteArrayInputStream(new byte[]{1, 2, 3}), "doc.pdf", "application/pdf", 3L);
        assertThat(result.decision()).isEqualTo(Decision.UNAVAILABLE);
    }
}
