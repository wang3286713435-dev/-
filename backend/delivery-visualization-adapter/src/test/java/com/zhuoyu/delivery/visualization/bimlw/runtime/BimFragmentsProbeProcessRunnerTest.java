package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptRecoveryContract;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimFragmentsProbeProcessRunnerTest {

    private static final String IMAGE =
        "registry.example/fragments@sha256:" + "c".repeat(64);
    private static final String CONTAINER_ID = "d".repeat(64);

    @TempDir
    Path temporaryDirectory;

    @Test
    void delegatesProbeToTheExactSharedRecoveryLifecycle() throws Exception {
        Fixture fixture = fixture();
        ProbeDaemon daemon = new ProbeDaemon();
        BimLwRestrictedContainerProcessRunner restricted =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                fixture.hostIdentity(),
                Duration.ofSeconds(2)
            );
        BimFragmentsProbeProcessRunner runner =
            new BimFragmentsProbeProcessRunner(
                restricted,
                Duration.ofSeconds(2)
            );

        runner.run(fixture.command());

        assertThat(daemon.requests).anyMatch(request ->
            request.arguments().contains("run")
                && request.arguments().contains("--rm")
                && request.arguments().contains(
                    "--cidfile=" + fixture.command()
                        .restrictedCommand().lifecycle().cidFile()
                )
        );
        assertThat(daemon.requests).anyMatch(request ->
            request.arguments().contains("inspect")
                && request.arguments().contains(CONTAINER_ID)
        );
        assertThat(daemon.requests).anyMatch(request ->
            request.arguments().contains("rm")
                && request.arguments().contains(CONTAINER_ID)
        );
        Path root = fixture.command().restrictedCommand()
            .lifecycle().cidFile().getParent();
        assertThat(root.resolve(
            ".bim-lw-container-recovery-fragments-probe.v1"
        )).doesNotExist();
        assertThat(root.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        )).isRegularFile();
    }

    @Test
    void rejectsAnyLegacyProbeCommandWithoutStartingAProcess() throws Exception {
        AtomicBoolean started = new AtomicBoolean();
        BimLwRestrictedContainerProcessRunner restricted =
            new BimLwRestrictedContainerProcessRunner(
                request -> {
                    started.set(true);
                    throw new AssertionError("must not start");
                },
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );
        BimFragmentsProbeProcessRunner runner =
            new BimFragmentsProbeProcessRunner(
                restricted,
                Duration.ofSeconds(1)
            );
        BimFragmentsProbeCommand legacy = new BimFragmentsProbeCommand(
            List.of("/usr/bin/podman", "run"),
            List.of("/usr/bin/podman", "ps"),
            temporaryDirectory.resolve("result.json"),
            "a".repeat(64),
            3L,
            "sha256:" + "c".repeat(64)
        );

        assertThatThrownBy(() -> runner.run(legacy))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID");
        assertThat(started).isFalse();
    }

    @Test
    void stopsBeforeProbeLaunchWhenTheRealAttemptLeaseIsLost()
        throws Exception {
        AtomicInteger ownershipChecks = new AtomicInteger();
        Fixture fixture = fixture(
            () -> ownershipChecks.getAndIncrement() == 0
        );
        ProbeDaemon daemon = new ProbeDaemon();
        BimFragmentsProbeProcessRunner runner =
            new BimFragmentsProbeProcessRunner(
                new BimLwRestrictedContainerProcessRunner(
                    daemon,
                    fixture.hostIdentity(),
                    Duration.ofSeconds(2)
                ),
                Duration.ofSeconds(2)
            );

        assertThatThrownBy(() -> runner.run(fixture.command()))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_LEASE_LOST");

        assertThat(ownershipChecks).hasValue(2);
        assertThat(daemon.requests).noneMatch(request ->
            request.arguments().size() > 1
                && request.arguments().get(1).equals("run")
        );
        Path root = fixture.command().restrictedCommand()
            .lifecycle().cidFile().getParent();
        assertThat(root.resolve(
            ".bim-lw-container-recovery-fragments-probe.v1"
        )).doesNotExist();
        assertThat(root.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        )).isRegularFile();
    }

    private Fixture fixture() throws Exception {
        return fixture(() -> true);
    }

    private Fixture fixture(
        BimLwRestrictedContainerOwnershipProbe ownershipProbe
    ) throws Exception {
        Path attemptRoot = Files.createDirectory(
            temporaryDirectory.resolve("attempt"),
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")
            )
        );
        Files.writeString(
            attemptRoot.resolve(".bim-lw-cleanup"),
            HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    attemptRoot.toString().getBytes(StandardCharsets.UTF_8)
                )
            ),
            StandardCharsets.US_ASCII
        );
        Files.setPosixFilePermissions(
            attemptRoot.resolve(".bim-lw-cleanup"),
            PosixFilePermissions.fromString("r--------")
        );
        Path prelaunch = attemptRoot.resolve(
            BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
        );
        Files.write(
            prelaunch,
            BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(
                BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(
                    attemptRoot
                )
            )
        );
        Files.setPosixFilePermissions(
            prelaunch,
            PosixFilePermissions.fromString("r--------")
        );
        String markerHash = BimLwRestrictedContainerLifecycle
            .readCleanupMarkerHash(attemptRoot);
        long uid = ((Number) Files.getAttribute(attemptRoot, "unix:uid"))
            .longValue();
        new BimLwV2LocalAttemptLaunchFence(uid, Duration.ofSeconds(1))
            .initialize(attemptRoot, markerHash);
        Path candidate = Files.createDirectories(
            attemptRoot.resolve("output/fragments-candidate-stage/candidate-package")
        );
        Path snapshot = Files.write(candidate.resolve("model.frag"), new byte[] {1, 2, 3});
        Path output = Files.createDirectory(
            attemptRoot.resolve("output/fragments-probe-stage"),
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")
            )
        );
        BimFragmentsProbeHostRuntimeIdentity identity = runtimeIdentity();
        BimFragmentsProbeCommand command =
            new BimFragmentsProbeContainerCommandBuilder(
                Path.of("/usr/bin/podman"),
                IMAGE,
                identity
            ).build(new BimFragmentsProbeInvocation(
                attemptRoot,
                candidate,
                snapshot,
                output,
                "a".repeat(64),
                3L,
                new BimLwV2ContainerExecutionScope(
                    "attempt-71",
                    "sha256:" + "8".repeat(64),
                    "sha256:" + "9".repeat(64)
                ),
                ownershipProbe
            ));
        return new Fixture(command, identity);
    }

    private BimFragmentsProbeHostRuntimeIdentity runtimeIdentity() throws Exception {
        Path home = temporaryDirectory.resolve("home");
        Path runtime = temporaryDirectory.resolve("runtime");
        Files.createDirectories(home);
        Files.createDirectories(runtime);
        long uid = ((Number) Files.getAttribute(temporaryDirectory, "unix:uid")).longValue();
        long gid = ((Number) Files.getAttribute(temporaryDirectory, "unix:gid")).longValue();
        return new BimFragmentsProbeHostRuntimeIdentity(uid, gid, home, runtime);
    }

    private record Fixture(
        BimFragmentsProbeCommand command,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity
    ) {}

    private static final class ProbeDaemon
        implements BimLwRestrictedContainerProcessRunner.ProcessFactory {

        private final CopyOnWriteArrayList<
            BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest
        > requests = new CopyOnWriteArrayList<>();
        private volatile boolean present;
        private BimLwRestrictedContainerLifecycle lifecycle;

        @Override
        public BimLwRestrictedContainerProcessRunner.ManagedProcess start(
            BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest request
        ) throws Exception {
            requests.add(request);
            List<String> argv = request.arguments();
            if (argv.size() > 1 && "run".equals(argv.get(1))) {
                lifecycle = lifecycleFrom(argv);
                Files.writeString(lifecycle.cidFile(), CONTAINER_ID);
                Path resultDirectory = lifecycle.cidFile().getParent()
                    .resolve("output/fragments-probe-stage/probe-result");
                Files.createDirectory(resultDirectory);
                Files.writeString(resultDirectory.resolve("result.json"), "{}");
                present = true;
                return Process.exited(0, new byte[0]);
            }
            if (argv.size() > 1 && "inspect".equals(argv.get(1))) {
                return present
                    ? Process.exited(0, attestation().getBytes(StandardCharsets.UTF_8))
                    : Process.exited(1, new byte[0]);
            }
            if (argv.size() > 1 && "rm".equals(argv.get(1))) {
                present = false;
                return Process.exited(0, new byte[0]);
            }
            if (argv.size() > 1 && "ps".equals(argv.get(1))) {
                return Process.exited(0, new byte[0]);
            }
            throw new AssertionError("unexpected argv: " + argv);
        }

        private BimLwRestrictedContainerLifecycle lifecycleFrom(List<String> argv) {
            String name = value(argv, "--name=");
            Path cid = Path.of(value(argv, "--cidfile="));
            String image = argv.stream()
                .filter(value -> value.equals(IMAGE))
                .findFirst()
                .orElseThrow();
            return new BimLwRestrictedContainerLifecycle(
                Path.of(argv.getFirst()),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                name,
                cid,
                label(argv, BimLwRestrictedContainerLifecycle.EXECUTION_HASH_LABEL),
                label(argv, BimLwRestrictedContainerLifecycle.LAUNCH_NONCE_LABEL),
                label(argv, BimLwRestrictedContainerLifecycle.SOURCE_BINDING_LABEL),
                label(argv, BimLwRestrictedContainerLifecycle.CLEANUP_MARKER_HASH_LABEL),
                "conversion",
                "fragments-probe",
                image,
                label(argv, BimLwRestrictedContainerLifecycle.EXPECTED_IMAGE_LABEL)
            );
        }

        private String attestation() {
            return String.join("\t",
                CONTAINER_ID,
                lifecycle.containerName(),
                lifecycle.expectedImageReference(),
                lifecycle.executionHash(),
                lifecycle.launchNonce(),
                lifecycle.role(),
                lifecycle.purpose(),
                lifecycle.sourceBindingDigest(),
                lifecycle.cleanupMarkerHash(),
                lifecycle.expectedImageDigest()
            );
        }

        private static String value(List<String> argv, String prefix) {
            return argv.stream().filter(v -> v.startsWith(prefix)).findFirst()
                .orElseThrow().substring(prefix.length());
        }

        private static String label(List<String> argv, String name) {
            return value(argv, "--label=" + name + "=");
        }
    }

    private static final class Process
        implements BimLwRestrictedContainerProcessRunner.ManagedProcess {

        private final InputStream stdout;
        private final CompletableFuture<Integer> exit;

        private Process(int code, byte[] stdout) {
            this.stdout = new ByteArrayInputStream(stdout);
            this.exit = CompletableFuture.completedFuture(code);
        }

        private static Process exited(int code, byte[] stdout) {
            return new Process(code, stdout);
        }

        @Override public InputStream stdout() { return stdout; }
        @Override public InputStream stderr() { return InputStream.nullInputStream(); }
        @Override public CompletableFuture<Integer> exitCode() { return exit; }
        @Override public void closeStdin() {}
        @Override public void killTree() {}
    }
}
