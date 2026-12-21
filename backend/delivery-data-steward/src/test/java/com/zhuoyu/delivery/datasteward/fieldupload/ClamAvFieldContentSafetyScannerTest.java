package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClamAvFieldContentSafetyScannerTest {

    @Test
    void acceptsOnlyAWellFormedCleanResponseAfterStreamingTheWholePayload() throws Exception {
        byte[] payload = "safe-payload".repeat(2_000).getBytes(StandardCharsets.US_ASCII);
        try (FakeClamAvServer server = new FakeClamAvServer("stream: OK\0", 0)) {
            ClamAvFieldContentSafetyScanner scanner = new ClamAvFieldContentSafetyScanner(
                "127.0.0.1", server.port(), 500, 500);

            FieldContentSafetyScanner.ScanResult result = scanner.scan(
                new ByteArrayInputStream(payload),
                "photo.jpg",
                "image/jpeg",
                (long) payload.length
            );

            server.await();
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
            assertThat(server.receivedBytes()).isEqualTo(payload.length);
        }
    }

    @Test
    void rejectsEicarWhenClamAvReportsItAsFound() throws Exception {
        byte[] eicar = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"
            .getBytes(StandardCharsets.US_ASCII);
        try (FakeClamAvServer server =
                 new FakeClamAvServer("stream: Eicar-Signature FOUND\0", 0)) {
            ClamAvFieldContentSafetyScanner scanner = new ClamAvFieldContentSafetyScanner(
                "127.0.0.1", server.port(), 500, 500);

            FieldContentSafetyScanner.ScanResult result = scanner.scan(
                new ByteArrayInputStream(eicar),
                "eicar.jpg",
                "image/jpeg",
                (long) eicar.length
            );

            server.await();
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
            assertThat(result.code()).isEqualTo("FIELD_UPLOAD_MALWARE_DETECTED");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"MaxFileSize", "MaxScanSize", "MaxRecursion", "MaxFiles"})
    void reportsEngineCoverageLimitWithoutCallingTheFileMalicious(String limit) throws Exception {
        byte[] payload = "isolated-limit-fixture".getBytes(StandardCharsets.US_ASCII);
        try (FakeClamAvServer server = new FakeClamAvServer(
            "stream: Heuristics.Limits.Exceeded." + limit + " FOUND\0", 0)) {
            var scanner = new ClamAvFieldContentSafetyScanner("127.0.0.1", server.port(), 500, 500);
            var result = scanner.scan(new ByteArrayInputStream(payload), "file.bin",
                "application/octet-stream", (long) payload.length);
            server.await();
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
            assertThat(result.code()).isEqualTo("FIELD_UPLOAD_SCAN_COVERAGE_EXCEEDED");
            assertThat(result.message()).doesNotContain("MaxFileSize", "Heuristics", "病毒");
        }
    }

    @Test
    void reportsACompleteStreamLimitReplyAsCoverageExceeded() throws Exception {
        byte[] payload = "isolated-limit-fixture".getBytes(StandardCharsets.US_ASCII);
        try (FakeClamAvServer server = new FakeClamAvServer("INSTREAM size limit exceeded. ERROR\0", 0)) {
            var scanner = new ClamAvFieldContentSafetyScanner("127.0.0.1", server.port(), 500, 500);
            var result = scanner.scan(new ByteArrayInputStream(payload), "file.bin",
                "application/octet-stream", (long) payload.length);
            server.await();
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
            assertThat(result.code()).isEqualTo("FIELD_UPLOAD_SCAN_COVERAGE_EXCEEDED");
        }
    }

    @Test
    void detectsEarlyInstreamLimitReplyWhenServerClosesSocketMidUpload() throws Exception {
        byte[] payload = new byte[2 * 1024 * 1024];
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread serverThread = Thread.ofPlatform().start(() -> {
                try (Socket socket = server.accept()) {
                    DataInputStream input = new DataInputStream(socket.getInputStream());
                    while (input.readUnsignedByte() != 0) {
                        // consume command
                    }
                    int firstLen = input.readInt();
                    if (firstLen > 0) {
                        input.skipNBytes(firstLen);
                    }
                    socket.getOutputStream().write(
                        "INSTREAM size limit exceeded. ERROR\0".getBytes(StandardCharsets.US_ASCII)
                    );
                    socket.getOutputStream().flush();
                } catch (IOException ignored) {
                    // client socket close expected after early error
                }
            });
            var scanner = new ClamAvFieldContentSafetyScanner("127.0.0.1", server.getLocalPort(), 500, 1_000);
            var result = scanner.scan(
                new ByteArrayInputStream(payload),
                "large.ifc",
                "application/ifc",
                (long) payload.length
            );
            serverThread.join(2_000);
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
            assertThat(result.code()).isEqualTo("FIELD_UPLOAD_SCAN_COVERAGE_EXCEEDED");
        }
    }

    @Test
    void failsClosedWhenTheClamAvResponseCannotBeParsed() throws Exception {
        byte[] payload = "safe".getBytes(StandardCharsets.US_ASCII);
        try (FakeClamAvServer server = new FakeClamAvServer("unexpected response\0", 0)) {
            ClamAvFieldContentSafetyScanner scanner = new ClamAvFieldContentSafetyScanner(
                "127.0.0.1", server.port(), 500, 500);

            FieldContentSafetyScanner.ScanResult result = scanner.scan(
                new ByteArrayInputStream(payload),
                "photo.jpg",
                "image/jpeg",
                (long) payload.length
            );

            server.await();
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
            assertThat(result.code()).isEqualTo("FIELD_UPLOAD_SCANNER_UNAVAILABLE");
        }
    }

    @Test
    void failsClosedWhenClamAvTimesOut() throws Exception {
        byte[] payload = "safe".getBytes(StandardCharsets.US_ASCII);
        try (FakeClamAvServer server = new FakeClamAvServer("stream: OK\0", 250)) {
            ClamAvFieldContentSafetyScanner scanner = new ClamAvFieldContentSafetyScanner(
                "127.0.0.1", server.port(), 500, 50);

            FieldContentSafetyScanner.ScanResult result = scanner.scan(
                new ByteArrayInputStream(payload),
                "photo.jpg",
                "image/jpeg",
                (long) payload.length
            );

            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
            assertThat(result.code()).isEqualTo("FIELD_UPLOAD_SCANNER_UNAVAILABLE");
        }
    }

    @Test
    void failsClosedWhenClamAvIsUnreachable() throws Exception {
        int closedPort;
        try (ServerSocket unused = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = unused.getLocalPort();
        }
        byte[] payload = "safe".getBytes(StandardCharsets.US_ASCII);
        ClamAvFieldContentSafetyScanner scanner = new ClamAvFieldContentSafetyScanner(
            "127.0.0.1", closedPort, 100, 100);

        FieldContentSafetyScanner.ScanResult result = scanner.scan(
            new ByteArrayInputStream(payload),
            "photo.jpg",
            "image/jpeg",
            (long) payload.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
        assertThat(result.code()).isEqualTo("FIELD_UPLOAD_SCANNER_UNAVAILABLE");
    }

    @Test
    void failsClosedWhenASeeminglyCleanResponseIsNotProtocolTerminated() throws Exception {
        byte[] payload = "safe".getBytes(StandardCharsets.US_ASCII);
        try (FakeClamAvServer server = new FakeClamAvServer("stream: OK", 0)) {
            ClamAvFieldContentSafetyScanner scanner = new ClamAvFieldContentSafetyScanner(
                "127.0.0.1", server.port(), 500, 500);

            FieldContentSafetyScanner.ScanResult result = scanner.scan(
                new ByteArrayInputStream(payload),
                "photo.jpg",
                "image/jpeg",
                (long) payload.length
            );

            server.await();
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
        }
    }

    private static final class FakeClamAvServer implements AutoCloseable {

        private final ServerSocket server;
        private final Thread thread;
        private final AtomicLong receivedBytes = new AtomicLong();
        private volatile Throwable failure;

        private FakeClamAvServer(String response, long responseDelayMillis) throws IOException {
            server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            thread = Thread.ofPlatform().start(() -> {
                try (Socket socket = server.accept()) {
                    DataInputStream input = new DataInputStream(socket.getInputStream());
                    readNullTerminatedCommand(input);
                    while (true) {
                        int length = input.readInt();
                        if (length == 0) {
                            break;
                        }
                        input.skipNBytes(length);
                        receivedBytes.addAndGet(length);
                    }
                    if (responseDelayMillis > 0) {
                        Thread.sleep(responseDelayMillis);
                    }
                    socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (Throwable exception) {
                    failure = exception;
                }
            });
        }

        private int port() {
            return server.getLocalPort();
        }

        private long receivedBytes() {
            return receivedBytes.get();
        }

        private void await() throws InterruptedException {
            thread.join(2_000);
            assertThat(thread.isAlive()).isFalse();
            assertThat(failure).isNull();
        }

        private static void readNullTerminatedCommand(DataInputStream input) throws IOException {
            while (input.readUnsignedByte() != 0) {
                // Protocol command is small and terminated by NUL.
            }
        }

        @Override
        public void close() throws Exception {
            server.close();
            thread.join(2_000);
        }
    }
}
