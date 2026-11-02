package com.zhuoyu.delivery.datasteward.nas.intake.content;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NasIntakeClamAvScannerTest {
    private static final String VERSION = "ClamAV 1.5.3/28172/Mon Nov  2 06:24:10 2026";

    @ParameterizedTest
    @ValueSource(strings={"stream: OK\0","stream: Eicar-Test-Signature FOUND\0"})
    void anUnqualifiedBestEffortAttemptStillDetectsMalwareButCannotReturnSafe(String reply) throws Exception {
        try(Daemon daemon=new Daemon(VERSION,reply,false)) {
            var properties=qualified(daemon.port());properties.setQualified(false);
            var scanner=new NasIntakeClamAvScanner(properties);
            var result=scanner.scanBestEffort(new ByteArrayInputStream(new byte[]{1}),"file","application/octet-stream",1L);
            assertThat(scanner.qualifiedMaxBytes()).isZero();
            assertThat(result.decision()).isEqualTo(reply.contains("FOUND")
                ?FieldContentSafetyScanner.Decision.REJECTED:FieldContentSafetyScanner.Decision.UNAVAILABLE);
            daemon.await();assertThat(daemon.received.get()).isEqualTo(1);
        }
    }

    @Test
    void defaultOrIncompleteQualificationDoesNotReadContentOrConnect() throws Exception {
        NasIntakeScannerProperties properties = new NasIntakeScannerProperties();
        var scanner = new NasIntakeClamAvScanner(properties);
        assertThat(scanner.qualifiedMaxBytes()).isZero();
        assertThat(scanner.scan(forbiddenInput(), "file", "application/octet-stream", 0L).code())
            .isEqualTo("NAS_INTAKE_SCANNER_NOT_QUALIFIED");
        properties = qualified(1);
        properties.setQualifiedFileMaxBytes(properties.getMaxInputBytes() - 1);
        scanner = new NasIntakeClamAvScanner(properties);
        assertThat(scanner.qualifiedMaxBytes()).isZero();
        assertThat(scanner.scan(forbiddenInput(), "file", "application/octet-stream", 0L).decision())
            .isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
        properties = qualified(1);
        properties.setHost("localhost");
        assertThat(new NasIntakeClamAvScanner(properties).qualifiedMaxBytes()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.5.4", "1.5.30", "1.5.3-rc"})
    void versionMismatchStopsBeforeFileContentOrInstream(String engine) throws Exception {
        try (Daemon daemon = new Daemon("ClamAV " + engine + "/28173/Tue Nov  3 06:24:10 2026", null, false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            assertThat(scanner.scan(forbiddenInput(), "file", "application/octet-stream", 1L).code())
                .isEqualTo("NAS_INTAKE_SCANNER_VERSION_MISMATCH");
            daemon.await();
            assertThat(daemon.received.get()).isZero();
        }
    }

    @Test
    void definitionVersionAndDateMayUpdateWithoutChangingTheQualifiedEngine() throws Exception {
        try (Daemon daemon = new Daemon("ClamAV 1.5.3/28173/Tue Nov 3 06:24:10 2026", "stream: OK\0", false, true)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            assertThat(scanner.scan(new ByteArrayInputStream(new byte[]{1}), "file", "application/octet-stream", 1L)
                .decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
            daemon.await();
            assertThat(daemon.received.get()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"-beta", "-rc"})
    void aQualifiedDocumentedPrereleaseSuffixIsComparedExactly(String suffix) throws Exception {
        String baseline = VERSION.replace("1.5.3/", "1.5.3" + suffix + "/");
        String updated = "ClamAV 1.5.3" + suffix + "/28173/Tue Nov  3 06:24:10 2026";
        try (Daemon daemon = new Daemon(updated, "stream: OK\0", false, true)) {
            var properties = qualified(daemon.port());
            properties.setQualifiedDaemonVersion(baseline);
            assertThat(new NasIntakeClamAvScanner(properties).scan(new ByteArrayInputStream(new byte[0]),
                "empty", "application/octet-stream", 0L).decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
            daemon.await();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "ClamAV 1.5.3",
        "ClamAV isolated-fixture/1/qualification",
        "ClamAV 1.5.3/28173/not-a-date",
        "ClamAV 1.5.3/28173/Mon Nov  3 06:24:10 2026",
        "ClamAV 1.5.3/28173/Tue Feb 31 06:24:10 2026",
        "ClamAV 1.5.3/0/Tue Nov  3 06:24:10 2026",
        "ClamAV 1.5.3/4294967296/Tue Nov  3 06:24:10 2026",
        "ClamAV 1.5.3/28173/Tue Nov  3 06:24:10 2026 trailing",
        "ClamAV 1.5.3-unknown/28173/Tue Nov  3 06:24:10 2026"})
    void malformedVersionCannotQualifyOrStartContentTransfer(String malformed) throws Exception {
        var properties = qualified(1);
        properties.setQualifiedDaemonVersion(malformed);
        assertThat(new NasIntakeClamAvScanner(properties).qualifiedMaxBytes()).isZero();
        try (Daemon daemon = new Daemon(malformed, null, false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            assertThat(scanner.scan(forbiddenInput(), "file", "application/octet-stream", 1L).code())
                .isEqualTo("NAS_INTAKE_SCANNER_VERSION_MISMATCH");
            daemon.await();
        }
    }

    @Test
    void emptyContentUsesARealScanAndACompleteCleanResponse() throws Exception {
        try (Daemon daemon = new Daemon(VERSION, "stream: OK\0", false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            assertThat(scanner.scan(new ByteArrayInputStream(new byte[0]), "empty", "application/octet-stream", 0L)
                .decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
            daemon.await();
            assertThat(daemon.instreamCommands.get()).isEqualTo(1);
            assertThat(daemon.received.get()).isZero();
        }
    }

    @Test
    void scansAllBytesWithoutDependingOnTheFilenameOrClosingInput() throws Exception {
        byte[] bytes = "普通内容".repeat(9000).getBytes(StandardCharsets.UTF_8);
        boolean[] closed = {false};
        InputStream source = new ByteArrayInputStream(bytes) {
            @Override public void close() { closed[0] = true; }
        };
        try (Daemon daemon = new Daemon(VERSION, "stream: OK\0", false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            assertThat(scanner.scan(source, "unknown.backup", "application/octet-stream", (long) bytes.length)
                .decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
            daemon.await();
            assertThat(daemon.received.get()).isEqualTo(bytes.length);
            assertThat(closed[0]).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"stream: Heuristics.Limits.Exceeded.MaxFileSize FOUND\0",
        "stream: Heuristics.Limits.Exceeded.MaxScanSize FOUND\0", "INSTREAM size limit exceeded. ERROR\0"})
    void daemonCoverageLimitsAreInfrastructureFailures(String response) throws Exception {
        try (Daemon daemon = new Daemon(VERSION, response, false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            var result = scanner.scan(new ByteArrayInputStream(new byte[]{1}), "file", "application/octet-stream", 1L);
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
            assertThat(result.code()).isEqualTo(FieldContentSafetyScanner.ScanResult.COVERAGE_EXCEEDED_CODE);
            daemon.await();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"stream: Heuristics.Encrypted FOUND\0",
        "stream: Heuristics.Encrypted.Zip FOUND\0", "stream: Heuristics.Encrypted.Doc FOUND\0",
        "stream: Heuristics.Encrypted.Zip.Member FOUND\0"})
    void encryptedContentIsUnavailableForCompleteInspectionRatherThanMalware(String response) throws Exception {
        try (Daemon daemon = new Daemon(VERSION, response, false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            var result = scanner.scan(new ByteArrayInputStream(new byte[]{1}), "file", "application/octet-stream", 1L);
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
            assertThat(result.code()).isEqualTo("NAS_INTAKE_CONTENT_ENCRYPTED");
            assertThat(result.message()).isEqualTo("文件已加密，无法完成内容检查");
            daemon.await();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"stream: Trojan.Encrypted.Payload FOUND\0",
        "stream: Prefix.Heuristics.Encrypted.Zip FOUND\0",
        "stream: Heuristics.Encryptedness FOUND\0",
        "stream: Heuristics.Encrypted.Zip-Trojan FOUND\0"})
    void unrelatedMalwareSignaturesContainingEncryptedRemainRejected(String response) throws Exception {
        try (Daemon daemon = new Daemon(VERSION, response, false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            var result = scanner.scan(new ByteArrayInputStream(new byte[]{1}), "file", "application/octet-stream", 1L);
            assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
            assertThat(result.code()).isEqualTo("FIELD_UPLOAD_MALWARE_DETECTED");
            daemon.await();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"stream: OK", "unexpected\0", "stream: OK\n\0"})
    void unknownOrIncompleteResponsesNeverBecomeSafe(String response) throws Exception {
        try (Daemon daemon = new Daemon(VERSION, response, false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            assertThat(scanner.scan(new ByteArrayInputStream(new byte[]{1}), "file", "application/octet-stream", 1L)
                .decision()).isEqualTo(FieldContentSafetyScanner.Decision.UNAVAILABLE);
            daemon.await();
        }
    }

    @Test
    void maliciousContentIsRejectedAndOversizedInputIsNotRead() throws Exception {
        try (Daemon daemon = new Daemon(VERSION, "stream: Test-Signature FOUND\0", false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            assertThat(scanner.scan(forbiddenInput(), "large", "application/octet-stream", scanner.qualifiedMaxBytes() + 1)
                .code()).isEqualTo(FieldContentSafetyScanner.ScanResult.COVERAGE_EXCEEDED_CODE);
            assertThat(scanner.scan(new ByteArrayInputStream(new byte[]{1}), "file", "application/octet-stream", 1L)
                .code()).isEqualTo("FIELD_UPLOAD_MALWARE_DETECTED");
            daemon.await();
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 2})
    void declaredSizeMismatchNeverSendsASuccessfulEndFrame(long declared) throws Exception {
        try (Daemon daemon = new Daemon(VERSION, null, false)) {
            var scanner = new NasIntakeClamAvScanner(qualified(daemon.port()));
            assertThat(scanner.scan(new ByteArrayInputStream(new byte[]{1}), "file", "application/octet-stream", declared)
                .code()).isEqualTo("FIELD_UPLOAD_SIZE_MISMATCH");
        }
    }

    @Test
    void totalNetworkDeadlineClosesASocketBlockedWhileWriting() throws Exception {
        try (Daemon daemon = new Daemon(VERSION, null, true)) {
            var properties = qualified(daemon.port());
            long size = 512L * 1024 * 1024;
            properties.setMaxInputBytes(size);
            properties.setQualifiedFileMaxBytes(size);
            properties.setQualifiedScanMaxBytes(size);
            properties.setQualifiedStreamMaxBytes(size);
            properties.setTotalTimeoutMillis(150);
            properties.setReadTimeoutMillis(5000);
            AtomicLong reads = new AtomicLong();
            InputStream zeros = new InputStream() {
                @Override public int read() { reads.incrementAndGet(); return 0; }
                @Override public int read(byte[] bytes, int offset, int length) {
                    java.util.Arrays.fill(bytes, offset, offset + length, (byte) 0);
                    reads.addAndGet(length); return length;
                }
            };
            long start = System.nanoTime();
            var result = new NasIntakeClamAvScanner(properties).scan(zeros, "large", "application/octet-stream", size);
            assertThat(result.code()).isEqualTo("NAS_INTAKE_SCANNER_TIMEOUT");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
            assertThat(reads.get()).isLessThan(size);
        }
    }

    private static InputStream forbiddenInput() {
        return new InputStream() { @Override public int read() { throw new AssertionError("content was read"); } };
    }

    private static NasIntakeScannerProperties qualified(int port) {
        var properties = new NasIntakeScannerProperties();
        properties.setQualified(true);
        properties.setQualificationReportSha256("a".repeat(64));
        properties.setQualifiedDaemonVersion(VERSION);
        properties.setMaxInputBytes(1024 * 1024);
        properties.setQualifiedStreamMaxBytes(1024 * 1024);
        properties.setQualifiedFileMaxBytes(1024 * 1024);
        properties.setQualifiedScanMaxBytes(1024 * 1024);
        properties.setAlertExceedsMaxQualified(true);
        properties.setPort(port);
        properties.setConnectTimeoutMillis(500);
        properties.setReadTimeoutMillis(500);
        properties.setTotalTimeoutMillis(2000);
        return properties;
    }

    private static final class Daemon implements AutoCloseable {
        private final ServerSocket server;
        private final Thread thread;
        private final AtomicLong received = new AtomicLong();
        private final AtomicLong instreamCommands = new AtomicLong();
        private final CountDownLatch release = new CountDownLatch(1);
        private volatile Socket active;
        private volatile Throwable failure;

        Daemon(String version, String response, boolean blockRead) throws IOException {
            this(version, response, blockRead, VERSION.equals(version));
        }
        Daemon(String version, String response, boolean blockRead, boolean expectScan) throws IOException {
            server = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
            thread = Thread.ofPlatform().daemon().start(() -> {
                try {
                    try (Socket socket = server.accept()) {
                        active = socket;
                        assertThat(command(socket)).isEqualTo("zVERSION");
                        socket.getOutputStream().write((version + "\0").getBytes(StandardCharsets.US_ASCII));
                    }
                    if (!expectScan) return;
                    try (Socket socket = server.accept()) {
                        active = socket;
                        assertThat(command(socket)).isEqualTo("zINSTREAM");
                        instreamCommands.incrementAndGet();
                        if (blockRead) { release.await(5, TimeUnit.SECONDS); return; }
                        DataInputStream input = new DataInputStream(socket.getInputStream());
                        for (int length; (length = input.readInt()) != 0;) {
                            assertThat(length).isBetween(1, 64 * 1024);
                            input.skipNBytes(length);
                            received.addAndGet(length);
                        }
                        if (response != null) socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                    }
                } catch (Throwable error) { failure = error; }
            });
        }
        int port() { return server.getLocalPort(); }
        void await() throws Exception {
            thread.join(2000);
            assertThat(thread.isAlive()).isFalse();
            assertThat(failure).isNull();
        }
        private static String command(Socket socket) throws IOException {
            StringBuilder result = new StringBuilder();
            for (int value; (value = socket.getInputStream().read()) > 0;) result.append((char) value);
            return result.toString();
        }
        @Override public void close() throws Exception {
            release.countDown();
            server.close();
            if (active != null) active.close();
            thread.join(2000);
            assertThat(thread.isAlive()).isFalse();
        }
    }
}
