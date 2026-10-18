package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimFragmentsProbeContainerCommandBuilderTest {

    private static final String IMAGE =
        "registry.example/zhuoyu/bim-fragments-worker@sha256:" + "c".repeat(64);

    @TempDir
    Path temporaryDirectory;

    @Test
    void freezesTheAttemptBoundRootlessProbeCommand() throws Exception {
        Fixture fixture = fixture();
        BimFragmentsProbeCommand command = builder().build(
            fixture.invocation()
        );

        assertThat(command.arguments()).containsSubsequence(
            "/opt/homebrew/bin/podman",
            "run",
            "--rm",
            "--name=" + command.restrictedCommand().containerName(),
            "--cidfile=" + command.restrictedCommand().cidFile()
        );
        assertThat(command.arguments()).contains(
            "--label=" + BimLwRestrictedContainerLifecycle.ROLE_LABEL
                + "=fragments-probe",
            "--pull=never",
            "--network=none",
            "--http-proxy=false",
            "--read-only",
            "--ipc=none",
            "--cap-drop=ALL",
            "--security-opt=no-new-privileges",
            "--userns=keep-id",
            "--user=" + fixture.identity().containerUser(),
            "--mount=type=bind,src=" + fixture.snapshot().toRealPath()
                + ",dst=/input/model.frag,ro=true",
            "--mount=type=bind,src=" + fixture.output().toRealPath()
                + ",dst=/output,rw=true",
            IMAGE,
            "/app/dist/src/fragments-probe-cli.js",
            "/output/probe-result/result.json",
            "a".repeat(64),
            "3",
            "sha256:" + "c".repeat(64)
        );
        assertThat(command.arguments()).doesNotContain("node", "sh", "bash", "-c");
        assertThat(command.resultPath()).isEqualTo(
            fixture.output().toRealPath().resolve("probe-result/result.json")
        );
        assertThat(command.restrictedCommand().hasAuthenticLaunchArguments())
            .isTrue();
    }

    @Test
    void rejectsAProbeOutputOutsideTheExactAttemptRoot() throws Exception {
        Fixture fixture = fixture();
        Path outside = Files.createDirectory(
            temporaryDirectory.resolve("outside"),
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")
            )
        );
        BimFragmentsProbeInvocation escaped = new BimFragmentsProbeInvocation(
            fixture.attemptRoot(),
            fixture.snapshot().getParent(),
            fixture.snapshot(),
            outside,
            "a".repeat(64),
            3L,
            fixture.invocation().executionScope(),
            fixture.invocation().ownershipProbe()
        );

        assertThatThrownBy(() -> builder().build(escaped))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID");
    }

    @Test
    void rejectsSymlinkedSnapshotsAndUnsafeChecksums() throws Exception {
        Fixture fixture = fixture();
        Path target = Files.write(
            fixture.snapshot().getParent().resolve("target.frag"),
            new byte[] {1, 2, 3}
        );
        Path symlink = fixture.snapshot().getParent().resolve("linked.frag");
        Files.createSymbolicLink(symlink, target);
        BimFragmentsProbeInvocation linked = new BimFragmentsProbeInvocation(
            fixture.attemptRoot(),
            fixture.snapshot().getParent(),
            symlink,
            fixture.output(),
            "a".repeat(64),
            3L,
            fixture.invocation().executionScope(),
            fixture.invocation().ownershipProbe()
        );
        assertThatThrownBy(() -> builder().build(linked))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID");

        BimFragmentsProbeInvocation injected = new BimFragmentsProbeInvocation(
            fixture.attemptRoot(),
            fixture.snapshot().getParent(),
            fixture.snapshot(),
            fixture.output(),
            "$(touch /tmp/pwned)",
            3L,
            fixture.invocation().executionScope(),
            fixture.invocation().ownershipProbe()
        );
        assertThatThrownBy(() -> builder().build(injected))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID");
    }

    private BimFragmentsProbeContainerCommandBuilder builder() throws Exception {
        return new BimFragmentsProbeContainerCommandBuilder(
            Path.of("/opt/homebrew/bin/podman"),
            IMAGE,
            runtimeIdentity()
        );
    }

    private Fixture fixture() throws Exception {
        Path attempt = Files.createDirectory(
            temporaryDirectory.resolve("attempt"),
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")
            )
        );
        Files.writeString(
            attempt.resolve(".bim-lw-cleanup"),
            "7".repeat(64),
            StandardCharsets.US_ASCII
        );
        Files.setPosixFilePermissions(
            attempt.resolve(".bim-lw-cleanup"),
            PosixFilePermissions.fromString("r--------")
        );
        Path candidate = Files.createDirectories(
            attempt.resolve("output/fragments-candidate-stage/candidate-package")
        );
        Path snapshot = Files.write(
            candidate.resolve("model.frag"),
            new byte[] {1, 2, 3}
        );
        Path output = Files.createDirectory(
            attempt.resolve("output/fragments-probe-stage"),
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")
            )
        );
        BimFragmentsProbeHostRuntimeIdentity identity = runtimeIdentity();
        BimFragmentsProbeInvocation invocation = new BimFragmentsProbeInvocation(
            attempt,
            candidate,
            snapshot,
            output,
            "a".repeat(64),
            3L,
            new BimLwV2ContainerExecutionScope(
                "attempt-1",
                "sha256:" + "8".repeat(64),
                "sha256:" + "9".repeat(64)
            ),
            () -> true
        );
        return new Fixture(attempt, snapshot, output, identity, invocation);
    }

    private BimFragmentsProbeHostRuntimeIdentity runtimeIdentity() throws Exception {
        Path home = temporaryDirectory.resolve("host-home");
        Path runtime = temporaryDirectory.resolve("host-runtime");
        Files.createDirectories(home);
        Files.createDirectories(runtime);
        long uid = ((Number) Files.getAttribute(temporaryDirectory, "unix:uid")).longValue();
        long gid = ((Number) Files.getAttribute(temporaryDirectory, "unix:gid")).longValue();
        return new BimFragmentsProbeHostRuntimeIdentity(uid, gid, home, runtime);
    }

    private record Fixture(
        Path attemptRoot,
        Path snapshot,
        Path output,
        BimFragmentsProbeHostRuntimeIdentity identity,
        BimFragmentsProbeInvocation invocation
    ) {}
}
