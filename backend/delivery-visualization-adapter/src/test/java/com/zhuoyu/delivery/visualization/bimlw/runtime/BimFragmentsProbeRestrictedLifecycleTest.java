package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimFragmentsProbeRestrictedLifecycleTest {

    private static final String IMAGE =
        "registry.example/zhuoyu/bim-fragments-worker@sha256:" + "c".repeat(64);

    @TempDir
    Path temporaryDirectory;

    @Test
    void bindsTheProbeToTheAttemptRecoveryIdentityBeforeLaunch() throws Exception {
        Path attemptRoot = Files.createDirectory(
            temporaryDirectory.resolve("attempt"),
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")
            )
        );
        Files.writeString(
            attemptRoot.resolve(".bim-lw-cleanup"),
            "7".repeat(64),
            StandardCharsets.US_ASCII,
            java.nio.file.StandardOpenOption.CREATE_NEW
        );
        Files.setPosixFilePermissions(
            attemptRoot.resolve(".bim-lw-cleanup"),
            PosixFilePermissions.fromString("r--------")
        );
        Path candidate = Files.createDirectories(
            attemptRoot.resolve("output/fragments-candidate-stage/candidate-package")
        );
        Path snapshot = Files.write(candidate.resolve("model.frag"), new byte[] {1, 2, 3});
        Path probeOutput = Files.createDirectory(
            attemptRoot.resolve("output/fragments-probe-stage"),
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")
            )
        );
        BimLwV2ContainerExecutionScope scope = new BimLwV2ContainerExecutionScope(
            "attempt-41",
            "sha256:" + "8".repeat(64),
            "sha256:" + "9".repeat(64)
        );
        BimFragmentsProbeContainerCommandBuilder builder =
            new BimFragmentsProbeContainerCommandBuilder(
                Path.of("/usr/bin/podman"),
                IMAGE,
                runtimeIdentity()
            );

        BimFragmentsProbeCommand command = builder.build(
            new BimFragmentsProbeInvocation(
                attemptRoot,
                candidate,
                snapshot,
                probeOutput,
                "a".repeat(64),
                3L,
                scope,
                () -> true
            )
        );

        assertThat(command.restrictedCommand()).isNotNull();
        assertThat(command.restrictedCommand().stage())
            .isEqualTo(BimLwRestrictedContainerStage.FRAGMENTS_PROBE);
        assertThat(command.restrictedCommand().lifecycle().role())
            .isEqualTo("fragments-probe");
        assertThat(command.restrictedCommand().lifecycle().cidFile().getParent())
            .isEqualTo(attemptRoot.toRealPath());
        assertThat(command.arguments()).contains(
            "--rm",
            "--cidfile=" + command.restrictedCommand().lifecycle().cidFile(),
            "--label=" + BimLwRestrictedContainerLifecycle.ROLE_LABEL
                + "=fragments-probe",
            "--label=" + BimLwRestrictedContainerLifecycle.CLEANUP_MARKER_HASH_LABEL
                + "=" + command.restrictedCommand().lifecycle().cleanupMarkerHash()
        );
        assertThat(command.resultPath())
            .isEqualTo(
                probeOutput.toRealPath().resolve("probe-result/result.json")
            );
    }

    private BimFragmentsProbeHostRuntimeIdentity runtimeIdentity() throws Exception {
        Path home = Files.createDirectory(temporaryDirectory.resolve("home"));
        Path runtime = Files.createDirectory(temporaryDirectory.resolve("runtime"));
        long uid = ((Number) Files.getAttribute(temporaryDirectory, "unix:uid")).longValue();
        long gid = ((Number) Files.getAttribute(temporaryDirectory, "unix:gid")).longValue();
        return new BimFragmentsProbeHostRuntimeIdentity(uid, gid, home, runtime);
    }
}
