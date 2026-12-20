package com.zhuoyu.delivery.app.bimlw;

import com.sun.security.auth.module.UnixSystem;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptContextPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptExecutionService;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipLostException;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.runtime.MacIfcWorkerRuntime;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class BimLwMacInstalledSiteTest {
    @TempDir Path temp;
    private final ManualClock clock = new ManualClock();
    private final Properties properties = new Properties();
    private ServerSocketChannel listener;
    private Path socket, stage, receipts;
    private BimLwMacInstalledSite site;

    @BeforeEach void install() throws Exception {
        assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("unix"));
        long uid = new UnixSystem().getUid();
        assumeTrue(uid > 0, "Production Mac worker runs as a non-root account");
        Path root = temp.toRealPath();
        Path attempts = privateDirectory(root.resolve("attempts"));
        receipts = privateDirectory(root.resolve("receipts"));
        Path slot = privateDirectory(root.resolve("slot"));
        Path lock = Files.createFile(slot.resolve("executor.lock"));
        Files.setPosixFilePermissions(lock, PosixFilePermissions.fromString("rw-------"));
        put("uid", uid);
        put("attempts-root", attempts);
        put("receipts-root", receipts);
        put("slot-root", slot);
        put("slot-lock", lock);
        put("root-device", Files.getAttribute(slot, "unix:dev"));
        put("root-inode", Files.getAttribute(slot, "unix:ino"));
        put("lock-device", Files.getAttribute(lock, "unix:dev"));
        put("lock-inode", Files.getAttribute(lock, "unix:ino"));
        for (var name : new String[]{"node", "docker", "stage", "verifier"}) {
            Path file = root.resolve(name.equals("stage") ? "stage.cjs" : name);
            Files.writeString(file, name);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
            put(name, file);
            put(name + "-sha256", digest(Files.readAllBytes(file)));
        }
        stage = root.resolve("stage.cjs");
        listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        listener.bind(null);
        socket = ((UnixDomainSocketAddress) listener.getLocalAddress()).getPath().toRealPath();
        put("socket", socket);
        var stat = Files.readAttributes(socket, "unix:dev,ino,uid,gid,mode,ctime");
        String socketRecord = "MAC_DOCKER_SOCKET_V1\n" + String.join("|", stat.get("dev").toString(),
            stat.get("ino").toString(), stat.get("uid").toString(), stat.get("gid").toString(),
            stat.get("mode").toString(), Long.toString(((FileTime) stat.get("ctime")).to(TimeUnit.NANOSECONDS))) + "\n";
        put("socket-identity", digest(socketRecord.getBytes(StandardCharsets.US_ASCII)));
        put("daemon-id", "fixture-daemon");
        put("max-source-bytes", 2048);
        put("memory-mib", 512);
        put("cpu-count", 1);
        put("stage-timeout-seconds", 30);
        var target = MacIfcWorkerRuntime.supportedTarget();
        put("target-worker-build-id", target.workerBuildId());
        put("target-converter-version", target.converterVersion());
        put("target-config-digest", target.configDigest());
        put("target-provider-version", target.providerVersion());
        Path config = Files.createFile(root.resolve("site.properties"),
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try (var output = Files.newOutputStream(config)) {
            properties.store(output, null);
        }
        Path jar = Files.writeString(root.resolve("service.jar"), "fixture");
        site = new BimLwMacInstalledSite(config, digest(Files.readAllBytes(config)),
            new NamedParameterJdbcTemplate(new DriverManagerDataSource()), clock, jar, "00000000-0000-0000-0000-000000000001");
    }

    @AfterEach void closeSocket() throws Exception {
        if (listener != null) listener.close();
        if (socket != null) Files.deleteIfExists(socket);
    }

    @Test void healthySamplingToleratesJitterAndRestartsAfterGapOrFailedCheck() {
        assertThrows(IllegalStateException.class, site.hostGate()::requireAdmission);
        sampleTwoMinutes();
        assertDoesNotThrow(site.hostGate()::requireAdmission);
        clock.now = clock.now.plusSeconds(5).plusNanos(1);
        site.sample(true);
        assertThrows(IllegalStateException.class, site.hostGate()::requireAdmission);
        sampleTwoMinutes();
        assertDoesNotThrow(site.hostGate()::requireAdmission);
        site.sample(false);
        site.sample(true);
        assertThrows(IllegalStateException.class, site.hostGate()::requireAdmission);
    }

    @Test void sameSizeChangedBinaryInvalidatesAnAdmittedHost() throws Exception {
        sampleTwoMinutes();
        site.hostGate().requireAdmission();
        Files.writeString(stage, "STAGE");
        site.sample(true);
        assertThrows(UncheckedIOException.class, site.hostGate()::requireSameHost);
    }

    @Test void recordsOnlyTheExactClaimBeforeMaterialization() throws Exception {
        var claim = new BimLwV2AttemptClaim(31, 25, 1, "f".repeat(64));
        var contexts = mock(BimLwV2AttemptContextPort.class);
        var factory = site.runtimeFactory(contexts);
        var root = site.attemptsRoot().resolve("attempt-25-31");
        var command = new BimLwV2AttemptExecutionService.Command(claim, "mac-site", 60L, root);
        when(contexts.loadForExecution(claim)).thenReturn(context(claim, "a".repeat(64)), context(claim, claim.fencingToken()));
        assertThrows(BimLwV2AttemptOwnershipLostException.class, () -> factory.create(command, () -> {}));
        var intent = receipts.resolve("claim-25-31-1/claim.json");
        assertFalse(Files.exists(intent));
        assertNotNull(factory.create(command, () -> {}));
        verify(contexts).assertStillOwned(claim);
        assertTrue(Files.isRegularFile(intent));
        assertFalse(Files.exists(root));
        assertThrows(UncheckedIOException.class, () -> factory.create(command, () -> {}));
    }

    @Test void autoBindRuntimeSocketToleratesStaleSocketIdentityAndDeviceNumbersAndRebindsOnSocketRestart() throws Exception {
        Path root = temp.toRealPath();
        Path config = root.resolve("site-autobind.properties");
        Path jar = root.resolve("service.jar");
        Path customSocketDir = Files.createTempDirectory(Path.of("/tmp"), "blw-");
        Path customSocket = customSocketDir.toRealPath().resolve("docker.sock");
        ServerSocketChannel firstListener = null;
        ServerSocketChannel secondListener = null;
        try {
            firstListener = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            firstListener.bind(UnixDomainSocketAddress.of(customSocket));
            Properties autoProps = new Properties();
            autoProps.putAll(properties);
            autoProps.setProperty("mac.ifc.root-device", "999999");
            autoProps.setProperty("mac.ifc.lock-device", "888888");
            autoProps.setProperty("mac.ifc.socket", customSocket.toString());
            autoProps.setProperty("mac.ifc.socket-identity", "0".repeat(64));
            Files.createFile(config, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try (var output = Files.newOutputStream(config)) {
                autoProps.store(output, null);
            }
            var autoSite = new BimLwMacInstalledSite(config, digest(Files.readAllBytes(config)),
                new NamedParameterJdbcTemplate(new DriverManagerDataSource()), clock, jar,
                "00000000-0000-0000-0000-000000000001", true);
            autoSite.sample(true);
            assertTrue(autoSite.available());
            assertFalse(autoSite.admitted());
            for (int i = 0; i < 60; i++) {
                clock.now = clock.now.plus(Duration.ofSeconds(2));
                autoSite.sample(true);
            }
            assertTrue(autoSite.admitted());
            assertDoesNotThrow(autoSite.hostGate()::requireAdmission);

            firstListener.close();
            firstListener = null;
            Files.deleteIfExists(customSocket);
            secondListener = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            secondListener.bind(UnixDomainSocketAddress.of(customSocket));

            assertThrows(UncheckedIOException.class, autoSite.hostGate()::requireSameHost);
            clock.now = clock.now.plus(Duration.ofSeconds(2));
            autoSite.sample(true);
            assertTrue(autoSite.available());
            assertDoesNotThrow(autoSite.hostGate()::requireSameHost);

            Files.writeString(stage, "STAGE");
            clock.now = clock.now.plus(Duration.ofSeconds(2));
            autoSite.sample(true);
            assertFalse(autoSite.available());
            assertThrows(UncheckedIOException.class, autoSite.hostGate()::requireSameHost);
        } finally {
            if (firstListener != null) firstListener.close();
            if (secondListener != null) secondListener.close();
            Files.deleteIfExists(customSocket);
            Files.deleteIfExists(customSocketDir);
        }
    }

    @Test void autoBindRuntimeSocketWaitsForMissingSocketAtStartupAndBindsWhenSocketAppears() throws Exception {
        Path root = temp.toRealPath();
        Path config = root.resolve("site-waiting.properties");
        Path jar = root.resolve("service.jar");
        Path customSocketDir = Files.createTempDirectory(Path.of("/tmp"), "blw-");
        Path customSocket = customSocketDir.toRealPath().resolve("docker.sock");
        ServerSocketChannel lateListener = null;
        try {
            Properties autoProps = new Properties();
            autoProps.putAll(properties);
            autoProps.setProperty("mac.ifc.root-device", "999999");
            autoProps.setProperty("mac.ifc.lock-device", "888888");
            autoProps.setProperty("mac.ifc.socket", customSocket.toString());
            autoProps.setProperty("mac.ifc.socket-identity", "0".repeat(64));
            Files.createFile(config, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try (var output = Files.newOutputStream(config)) {
                autoProps.store(output, null);
            }
            var autoSite = new BimLwMacInstalledSite(config, digest(Files.readAllBytes(config)),
                new NamedParameterJdbcTemplate(new DriverManagerDataSource()), clock, jar,
                "00000000-0000-0000-0000-000000000001", true);
            autoSite.sample(true);
            assertFalse(autoSite.available());

            lateListener = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            lateListener.bind(UnixDomainSocketAddress.of(customSocket));
            clock.now = clock.now.plus(Duration.ofSeconds(2));
            autoSite.sample(true);
            assertTrue(autoSite.available());
            assertDoesNotThrow(autoSite.hostGate()::requireSameHost);
        } finally {
            if (lateListener != null) lateListener.close();
            Files.deleteIfExists(customSocket);
            Files.deleteIfExists(customSocketDir);
        }
    }

    private BimLwV2AttemptContext context(BimLwV2AttemptClaim claim, String fence) {
        return new BimLwV2AttemptContext(claim.attemptId(), claim.jobId(), 1, claim.leaseEpoch(), fence,
            1, 2, 3, "ba5a5d91-32a4-465f-8d43-20efbde3d3d9", 4, 5, 6, 7, "version-1",
            "c".repeat(64), 1024, "application/ifc", "BIM_VIEW", "bim-lw-artifact-set/3", "IFC_OPEN_SOURCE", site.target());
    }
    private void sampleTwoMinutes() {
        site.sample(true);
        for (int i = 0; i < 60; i++) {
            clock.now = clock.now.plus(Duration.ofSeconds(2));
            site.sample(true);
        }
    }
    private void put(String name, Object value) { properties.setProperty("mac.ifc." + name, value.toString()); }
    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    private static Path privateDirectory(Path path) throws Exception {
        return Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }
    private static final class ManualClock extends Clock {
        private Instant now = Instant.parse("2026-11-21T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
