package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2SourceMaterializationPort.LocalSourceIdentity;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.*;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MacIfcWorkerRuntimeTest {
    @TempDir Path parent;
    private final byte[] sample = "ISO-10303-21;".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static Path input(Path root, byte[] bytes) throws Exception {
        Files.createDirectory(root, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Path marker = root.resolve(".bim-lw-cleanup");
        Files.writeString(marker, sha(UUID.randomUUID().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        Files.setPosixFilePermissions(marker, PosixFilePermissions.fromString("r--------"));
        long uid = ((Number)Files.getAttribute(root, "unix:uid")).longValue();
        new BimLwV2LocalAttemptLaunchFence(uid, Duration.ofSeconds(1))
            .initialize(root, BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(root));
        Files.createDirectory(root.resolve("input"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Path source = Files.write(root.resolve("input/source.ifc"), bytes);
        Files.setPosixFilePermissions(source, PosixFilePermissions.fromString("r--------"));
        return source;
    }

    static BimLwV2IfcWorkerRuntimePort.Command command(Path root, Path source, String digest, AtomicBoolean owned) throws Exception {
        var model = new BimLwV2IfcWorkerRuntimePort.ModelIdentity(21, 37, 31, "6c1b5dfa-7cc8-491c-8741-56ce9b0b99fb", 42, 43, 44,
            digest, Files.size(source), "application/ifc");
        var scope = BimLwV2ContainerExecutionScope.forPersistentAttempt(17, 2, "fixture-epoch", "fixture-owner", model);
        return new BimLwV2IfcWorkerRuntimePort.Command(source, root.resolve("output"), model, MacIfcWorkerRuntime.supportedTarget(),
            () -> { if (!owned.get()) throw new IllegalStateException("isolated lease revoked"); },
            new LocalSourceIdentity(Files.readAttributes(source, BasicFileAttributes.class).fileKey().toString(), Files.size(source), digest), scope);
    }

    private MacIfcWorkerRuntime.Site fixtureSite(Path root, long maxSource) throws Exception {
        Path script = Files.writeString(parent.resolve("stage.cjs"), "/* never launched */");
        return new MacIfcWorkerRuntime.Site(Path.of("/usr/bin/false"), script, sha(Files.readAllBytes(script)),
            Path.of("/usr/bin/false"), parent.resolve("isolated.sock"), "c".repeat(64), "test-engine",
            12, root, new MacIfcWorkerRuntime.Budget(maxSource, 512, 1, Duration.ofMinutes(1)));
    }

    static MacPinnedIfcRuntimeAdapter.HostAuthority syntheticHost(BimLwV2ContainerExecutionScope scope, MacIfcWorkerRuntime.Site site) {
        return new MacPinnedIfcRuntimeAdapter.HostAuthority() {
            public MacPinnedIfcRuntimeAdapter.HostEvidence latestFor(BimLwV2ContainerExecutionScope expected) {
                assertEquals(scope, expected);
                var now = Instant.now();
                return new MacPinnedIfcRuntimeAdapter.HostEvidence(now.minusSeconds(125), now, site.backendPid(), site.runnerSha256());
            }
            public void assertSlotHeld(BimLwV2ContainerExecutionScope expected) { assertEquals(scope, expected); }
        };
    }

    @Test void rejectsDriftWithoutLaunchingOrCreatingOutput() throws Exception {
        Path root = parent.toRealPath().resolve("attempt");
        Path source = input(root, sample);
        String digest = sha(sample);
        var owned = new AtomicBoolean(true);
        var cmd = command(root, source, digest, owned);
        var site = fixtureSite(root, 1024);
        var worker = MacIfcWorkerRuntime.forClaim(cmd.modelIdentity(), cmd.desiredTarget(), cmd.executionScope(), site,
            syntheticHost(cmd.executionScope(), site), Clock.systemUTC());
        Files.setPosixFilePermissions(source, PosixFilePermissions.fromString("rw-------"));
        Files.write(source, new byte[sample.length]);
        assertEquals("BIM_LW_MAC_SOURCE_IDENTITY_CHANGED", assertThrows(BimLwV2IfcWorkerRuntimeException.class, () -> worker.execute(cmd)).code());
        assertFalse(Files.exists(cmd.outputRoot()));
        owned.set(false);
        assertEquals("BIM_LW_MAC_OWNERSHIP_LOST", assertThrows(BimLwV2IfcWorkerRuntimeException.class, () -> worker.execute(cmd)).code());
    }

    @Test void insufficientHostBudgetDefersBeforeLaunching() throws Exception {
        Path root = parent.toRealPath().resolve("attempt");
        Path source = input(root, sample);
        var cmd = command(root, source, sha(sample), new AtomicBoolean(true));
        var site = fixtureSite(root, 3);
        var worker = MacIfcWorkerRuntime.forClaim(cmd.modelIdentity(), cmd.desiredTarget(), cmd.executionScope(), site,
            syntheticHost(cmd.executionScope(), site), Clock.systemUTC());
        var rejected = assertThrows(BimLwV2IfcWorkerRuntimeException.class, () -> worker.execute(cmd));
        assertEquals(BimLwV2IfcWorkerRuntimeException.Disposition.RETRYABLE, rejected.disposition());
        assertFalse(Files.exists(cmd.outputRoot()));
    }

    @Test void includesPinnedArm64ConversionConfigAndExistingSourceLimit() {
        var target = MacIfcWorkerRuntime.supportedTarget();
        assertEquals("8d67c3dae949db733ac225ea1e6a8c2e2ceb185dbd974db1ae5633a1e1e0bfb8", target.configDigest());
        assertEquals(MacIfcWorkerRuntime.IFC_LEAF, target.providerVersion());
        assertDoesNotThrow(() -> new MacIfcWorkerRuntime.Budget(1024L << 20, 4096, 2, Duration.ofMinutes(45)));
        assertThrows(IllegalArgumentException.class, () -> new MacIfcWorkerRuntime.Budget(1025L << 20, 512, 1, Duration.ofSeconds(60)));
    }
}
