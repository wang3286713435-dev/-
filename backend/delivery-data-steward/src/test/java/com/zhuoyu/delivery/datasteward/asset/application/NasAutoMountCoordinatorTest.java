package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class NasAutoMountCoordinatorTest {

    @TempDir
    Path tempDir;

    @Test
    void skipsHelperWhenAnyMappedRootIsAlreadyReadable() throws Exception {
        Path mounted = Files.createDirectories(tempDir.resolve("mounted"));
        AtomicInteger calls = new AtomicInteger();
        NasAutoMountCoordinator coordinator = coordinator(
            (helper, timeout) -> {
                calls.incrementAndGet();
                return NasMountCommandRunner.RunOutcome.SUCCESS;
            }, new AtomicLong(1L));

        var result = coordinator.ensureMounted(List.of(mapping(mounted)));

        assertThat(result.reachable()).isTrue();
        assertThat(result.outcomeCode()).isEqualTo("NAS_ALREADY_MOUNTED");
        assertThat(calls).hasValue(0);
    }

    @Test
    void runsSecureHelperOnceAndRechecksMappedRoots() throws Exception {
        Path mountRoot = tempDir.resolve("recovered");
        Path helper = secureHelper();
        AtomicInteger calls = new AtomicInteger();
        NasAutoMountCoordinator coordinator = coordinator(
            (ignored, timeout) -> {
                calls.incrementAndGet();
                try {
                    Files.createDirectories(mountRoot);
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
                return NasMountCommandRunner.RunOutcome.SUCCESS;
            }, new AtomicLong(1L));
        ReflectionTestUtils.setField(coordinator, "helperPath", helper.toString());

        var result = coordinator.ensureMounted(List.of(mapping(mountRoot)));

        assertThat(result.reachable()).isTrue();
        assertThat(result.attempted()).isTrue();
        assertThat(result.outcomeCode()).isEqualTo("NAS_MOUNT_RECOVERED");
        assertThat(calls).hasValue(1);
    }

    @Test
    void insecureHelperFailsClosedWithoutExecution() throws Exception {
        Path helper = Files.writeString(tempDir.resolve("insecure-helper.sh"), "#!/bin/sh\nexit 0\n");
        Files.setPosixFilePermissions(helper, Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_WRITE));
        AtomicInteger calls = new AtomicInteger();
        NasAutoMountCoordinator coordinator = coordinator(
            (ignored, timeout) -> {
                calls.incrementAndGet();
                return NasMountCommandRunner.RunOutcome.SUCCESS;
            }, new AtomicLong(1L));
        ReflectionTestUtils.setField(coordinator, "helperPath", helper.toString());

        var result = coordinator.ensureMounted(List.of(mapping(tempDir.resolve("missing"))));

        assertThat(result.reachable()).isFalse();
        assertThat(result.outcomeCode()).isEqualTo("NAS_MOUNT_HELPER_INVALID");
        assertThat(calls).hasValue(0);
    }

    @Test
    void symbolicLinkHelperFailsClosedWithoutExecution() throws Exception {
        Path helper = secureHelper();
        Path symbolicLink = tempDir.resolve("mount-helper-link.sh");
        Files.createSymbolicLink(symbolicLink, helper);
        AtomicInteger calls = new AtomicInteger();
        NasAutoMountCoordinator coordinator = coordinator(
            (ignored, timeout) -> {
                calls.incrementAndGet();
                return NasMountCommandRunner.RunOutcome.SUCCESS;
            }, new AtomicLong(1L));
        ReflectionTestUtils.setField(coordinator, "helperPath", symbolicLink.toString());

        var result = coordinator.ensureMounted(List.of(mapping(tempDir.resolve("missing"))));

        assertThat(result.reachable()).isFalse();
        assertThat(result.outcomeCode()).isEqualTo("NAS_MOUNT_HELPER_INVALID");
        assertThat(calls).hasValue(0);
    }

    @Test
    void failedAttemptEntersCooldownBeforeAnotherProcessCanStart() throws Exception {
        Path helper = secureHelper();
        AtomicInteger calls = new AtomicInteger();
        AtomicLong nanoTime = new AtomicLong(1_000L);
        NasAutoMountCoordinator coordinator = coordinator(
            (ignored, timeout) -> {
                calls.incrementAndGet();
                return NasMountCommandRunner.RunOutcome.FAILED;
            }, nanoTime);
        ReflectionTestUtils.setField(coordinator, "helperPath", helper.toString());
        ReflectionTestUtils.setField(coordinator, "cooldownMs", 60_000L);

        var first = coordinator.ensureMounted(List.of(mapping(tempDir.resolve("missing"))));
        nanoTime.addAndGet(Duration.ofSeconds(1).toNanos());
        var second = coordinator.ensureMounted(List.of(mapping(tempDir.resolve("missing"))));

        assertThat(first.outcomeCode()).isEqualTo("NAS_MOUNT_FAILED");
        assertThat(second.outcomeCode()).isEqualTo("NAS_MOUNT_COOLDOWN");
        assertThat(calls).hasValue(1);
    }

    @Test
    void timeoutIsReportedWithoutPretendingMountRecovered() throws Exception {
        Path helper = secureHelper();
        NasAutoMountCoordinator coordinator = coordinator(
            (ignored, timeout) -> NasMountCommandRunner.RunOutcome.TIMED_OUT,
            new AtomicLong(1L));
        ReflectionTestUtils.setField(coordinator, "helperPath", helper.toString());

        var result = coordinator.ensureMounted(List.of(mapping(tempDir.resolve("missing"))));

        assertThat(result.reachable()).isFalse();
        assertThat(result.attempted()).isTrue();
        assertThat(result.outcomeCode()).isEqualTo("NAS_MOUNT_TIMED_OUT");
    }

    @Test
    void relativeHelperPathFailsClosed() {
        AtomicInteger calls = new AtomicInteger();
        NasAutoMountCoordinator coordinator = coordinator(
            (ignored, timeout) -> {
                calls.incrementAndGet();
                return NasMountCommandRunner.RunOutcome.SUCCESS;
            }, new AtomicLong(1L));
        ReflectionTestUtils.setField(coordinator, "helperPath", "mount-helper.sh");

        var result = coordinator.ensureMounted(List.of(mapping(tempDir.resolve("missing"))));

        assertThat(result.outcomeCode()).isEqualTo("NAS_MOUNT_HELPER_INVALID");
        assertThat(calls).hasValue(0);
    }

    @Test
    void disabledRecoveryReportsUnavailableWithoutStartingProcess() {
        AtomicInteger calls = new AtomicInteger();
        NasAutoMountCoordinator coordinator = coordinator(
            (ignored, timeout) -> {
                calls.incrementAndGet();
                return NasMountCommandRunner.RunOutcome.SUCCESS;
            }, new AtomicLong(1L));
        ReflectionTestUtils.setField(coordinator, "enabled", false);

        var result = coordinator.ensureMounted(List.of(mapping(tempDir.resolve("missing"))));

        assertThat(result.reachable()).isFalse();
        assertThat(result.outcomeCode()).isEqualTo("NAS_MOUNT_UNAVAILABLE");
        assertThat(calls).hasValue(0);
    }

    private NasAutoMountCoordinator coordinator(
        NasMountCommandRunner runner,
        AtomicLong nanoTime
    ) {
        NasAutoMountCoordinator coordinator = new NasAutoMountCoordinator(runner, nanoTime::get);
        ReflectionTestUtils.setField(coordinator, "enabled", true);
        ReflectionTestUtils.setField(coordinator, "timeoutMs", 5_000L);
        ReflectionTestUtils.setField(coordinator, "cooldownMs", 60_000L);
        return coordinator;
    }

    private Path secureHelper() throws Exception {
        Path helper = Files.writeString(tempDir.resolve("mount-helper.sh"), "#!/bin/sh\nexit 0\n");
        Files.setPosixFilePermissions(helper, Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE));
        return helper;
    }

    private PathMappingResponse mapping(Path path) {
        return new PathMappingResponse(
            11L, 503L, "P503", "Project 503", "NAS", path.toString(),
            "PREFIX", true, 0, null, Instant.EPOCH);
    }
}
