package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptRecoveryContract;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimLwRestrictedContainerShutdownHookTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void sigtermUsesTheIdempotentCleanupCoordinatorWithoutAContainerRuntime()
        throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase();
        Assumptions.assumeTrue(os.contains("mac") || os.contains("linux"));
        Path java = Path.of(
            System.getProperty("java.home"),
            "bin",
            "java"
        );
        Path childLog = temporaryDirectory.resolve("child.log");
        Process child = new ProcessBuilder(
            java.toString(),
            "-cp",
            System.getProperty("java.class.path"),
            ShutdownHookFixture.class.getName(),
            temporaryDirectory.toString()
        ).redirectErrorStream(true)
            .redirectOutput(childLog.toFile())
            .start();
        try {
            awaitFile(
                temporaryDirectory.resolve("attested.receipt"),
                child,
                childLog,
                Duration.ofSeconds(8)
            );

            child.destroy();
            boolean exited = child.waitFor(10L, TimeUnit.SECONDS);
            if (!exited) child.destroyForcibly();
            String output = childDiagnostics(childLog);

            assertThat(exited).as(output).isTrue();
            assertThat(temporaryDirectory.resolve("rm-count.receipt"))
                .as(output)
                .hasContent("1");
            assertThat(temporaryDirectory.resolve("exact-id.receipt"))
                .as(output)
                .hasContent(ShutdownHookFixture.ID);
            assertThat(temporaryDirectory.resolve("container-present.marker"))
                .as(output)
                .doesNotExist();
            assertThat(temporaryDirectory.resolve(
                ".shutdown-hook-container.cid"
            )).as(output).doesNotExist();
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private static void awaitFile(
        Path receipt,
        Process child,
        Path childLog,
        Duration timeout
    ) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (
            !Files.isRegularFile(receipt)
                && child.isAlive()
                && System.nanoTime() < deadline
        ) {
            Thread.sleep(10L);
        }
        assertThat(receipt)
            .as(childDiagnostics(childLog))
            .isRegularFile();
    }

    private static String childDiagnostics(Path childLog) throws Exception {
        return Files.isRegularFile(childLog)
            ? Files.readString(childLog, StandardCharsets.UTF_8)
            : "child log is unavailable";
    }

    public static final class ShutdownHookFixture {

        static final String ID = "7".repeat(64);

        private ShutdownHookFixture() {
        }

        public static void main(String[] arguments) throws Exception {
            Path root = Path.of(arguments[0]).toAbsolutePath().normalize();
            Path input = Files.createDirectory(root.resolve("input"));
            Files.writeString(input.resolve("source.ifc"), "ISO-10303-21;");
            Path cleanupMarker = root.resolve(".bim-lw-cleanup");
            Files.writeString(
                cleanupMarker,
                HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                        root.toString().getBytes(StandardCharsets.UTF_8)
                    )
                )
            );
            Files.setPosixFilePermissions(
                cleanupMarker,
                Set.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ)
            );
            String cleanupMarkerHash =
                BimLwRestrictedContainerLifecycle.readCleanupMarkerHash(root);
            Path prelaunch = root.resolve(
                BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
            );
            Files.write(
                prelaunch,
                BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(
                    cleanupMarkerHash
                )
            );
            Files.setPosixFilePermissions(
                prelaunch,
                Set.of(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ
                )
            );
            Path output = Files.createDirectory(root.resolve("output-stage"));
            Path home = Files.createDirectory(root.resolve("home"));
            Path runtimeDirectory = Files.createDirectory(
                root.resolve("runtime")
            );
            long uid = ((Number) Files.getAttribute(root, "unix:uid"))
                .longValue();
            new BimLwV2LocalAttemptLaunchFence(
                uid,
                Duration.ofSeconds(1)
            ).initialize(root, cleanupMarkerHash);
            long gid = ((Number) Files.getAttribute(root, "unix:gid"))
                .longValue();
            BimFragmentsProbeHostRuntimeIdentity hostIdentity =
                new BimFragmentsProbeHostRuntimeIdentity(
                    uid,
                    gid,
                    home,
                    runtimeDirectory
                );
            BimLwRestrictedWorkerIdentity worker =
                new BimLwRestrictedWorkerIdentity(
                    "registry.invalid/worker@sha256:" + "a".repeat(64),
                    "sha256:" + "a".repeat(64),
                    "git-" + "b".repeat(40)
                );
            BimLwRestrictedContainerLifecycle lifecycle =
                new BimLwRestrictedContainerLifecycle(
                    Path.of("/fake/podman"),
                    BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                    "shutdown-hook-container",
                    root.resolve(".shutdown-hook-container.cid"),
                    "sha256:" + "c".repeat(64),
                    "sha256:" + "d".repeat(64),
                    "sha256:" + "e".repeat(64),
                    cleanupMarkerHash,
                    "conversion",
                    "ifc-evidence",
                    worker.imageReference(),
                    worker.imageDigest()
                );
            BimLwRestrictedContainerCommand command = command(
                root,
                output,
                hostIdentity,
                lifecycle,
                worker
            );
            FakeLifecycleRuntime fake = new FakeLifecycleRuntime(
                root,
                lifecycle
            );
            new BimLwRestrictedContainerProcessRunner(
                fake,
                hostIdentity,
                Duration.ofMinutes(1)
            ).run(command, fake::stillOwnedAndSignalReady);
            throw new AssertionError("fixture returned without SIGTERM");
        }

        private static BimLwRestrictedContainerCommand command(
            Path root,
            Path output,
            BimFragmentsProbeHostRuntimeIdentity hostIdentity,
            BimLwRestrictedContainerLifecycle lifecycle,
            BimLwRestrictedWorkerIdentity worker
        ) {
            List<String> argv = new ArrayList<>();
            argv.addAll(List.of(
                lifecycle.runtimeExecutable().toString(),
                "run",
                "--rm",
                "--name=" + lifecycle.containerName(),
                "--cidfile=" + lifecycle.cidFile()
            ));
            argv.addAll(lifecycle.labelArguments());
            argv.addAll(List.of(
                "--pull=never",
                "--network=none",
                "--http-proxy=false",
                "--read-only",
                "--ipc=none",
                "--cap-drop=ALL",
                "--security-opt=no-new-privileges",
                "--userns=keep-id",
                "--user=" + hostIdentity.containerUser(),
                "--pids-limit=256",
                "--cpus=4",
                "--memory=8192m",
                "--memory-swap=8192m",
                "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=2048m",
                "--ulimit=nofile=4096:4096",
                "--ulimit=fsize=4294967296:4294967296",
                "--env=HOME=/tmp",
                "--env=TMPDIR=/tmp",
                "--env=PYTHONDONTWRITEBYTECODE=1",
                "--env=PYTHONUNBUFFERED=1",
                "--mount=type=bind,src=" + root.resolve("input/source.ifc")
                    + ",dst=/attempt/input/source.ifc,ro=true",
                "--mount=type=bind,src=" + output
                    + ",dst=/attempt/output",
                "--entrypoint=zhuoyu-ifc-evidence",
                worker.imageReference(),
                "--attempt-root",
                "/attempt",
                "--source",
                "input/source.ifc",
                "--output",
                "output/evidence",
                "--worker-build-id",
                worker.bakedWorkerBuildId()
            ));
            return new BimLwRestrictedContainerCommand(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                argv,
                lifecycle,
                output,
                output.resolve("evidence"),
                output.resolve("evidence/manifest.json"),
                4096L,
                Set.of("manifest.json"),
                "output/evidence/manifest.json",
                worker
            );
        }

        private static final class FakeLifecycleRuntime
            implements BimLwRestrictedContainerProcessRunner.ProcessFactory {

            private final Path root;
            private final BimLwRestrictedContainerLifecycle lifecycle;
            private final AtomicBoolean present = new AtomicBoolean();
            private final AtomicInteger removals = new AtomicInteger();
            private final AtomicInteger ownershipChecks = new AtomicInteger();

            private FakeLifecycleRuntime(
                Path root,
                BimLwRestrictedContainerLifecycle lifecycle
            ) {
                this.root = root;
                this.lifecycle = lifecycle;
            }

            @Override
            public BimLwRestrictedContainerProcessRunner.ManagedProcess start(
                BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest request
            ) throws Exception {
                return switch (request.arguments().get(1)) {
                    case "run" -> run();
                    case "inspect" -> inspect();
                    case "rm" -> remove(request.arguments());
                    case "ps" -> list();
                    default -> throw new AssertionError("unexpected fake op");
                };
            }

            private FakeProcess run() throws Exception {
                present.set(true);
                Files.writeString(lifecycle.cidFile(), ID + "\n");
                Files.writeString(
                    root.resolve("container-present.marker"),
                    lifecycle.containerName()
                );
                return FakeProcess.running();
            }

            private FakeProcess inspect() throws Exception {
                if (!present.get()) return FakeProcess.exited(1, "");
                String output = String.join(
                    "\t",
                    ID,
                    "/" + lifecycle.containerName(),
                    lifecycle.expectedImageReference(),
                    lifecycle.executionHash(),
                    lifecycle.launchNonce(),
                    lifecycle.role(),
                    lifecycle.purpose(),
                    lifecycle.sourceBindingDigest(),
                    lifecycle.cleanupMarkerHash(),
                    lifecycle.expectedImageDigest()
                ) + "\n";
                return FakeProcess.exited(0, output);
            }

            private boolean stillOwnedAndSignalReady() {
                if (ownershipChecks.incrementAndGet() == 4) {
                    try {
                        Files.writeString(root.resolve("attested.receipt"), ID);
                    } catch (Exception unavailable) {
                        throw new IllegalStateException(
                            "cannot publish attested ready receipt",
                            unavailable
                        );
                    }
                }
                return true;
            }

            private FakeProcess remove(List<String> arguments) throws Exception {
                if (!arguments.getLast().equals(ID)) {
                    throw new AssertionError("cleanup did not use exact ID");
                }
                int count = removals.incrementAndGet();
                Files.writeString(
                    root.resolve("rm-count.receipt"),
                    Integer.toString(count)
                );
                Files.writeString(root.resolve("exact-id.receipt"), ID);
                present.set(false);
                Files.deleteIfExists(
                    root.resolve("container-present.marker")
                );
                return FakeProcess.exited(0, "");
            }

            private FakeProcess list() {
                String output = present.get()
                    ? ID + "\t" + lifecycle.containerName() + "\n"
                    : "";
                return FakeProcess.exited(0, output);
            }
        }

        private static final class FakeProcess
            implements BimLwRestrictedContainerProcessRunner.ManagedProcess {

            private final InputStream stdout;
            private final InputStream stderr = new ByteArrayInputStream(
                new byte[0]
            );
            private final CompletableFuture<Integer> exitCode;

            private FakeProcess(String stdout, CompletableFuture<Integer> exit) {
                this.stdout = new ByteArrayInputStream(
                    stdout.getBytes(StandardCharsets.UTF_8)
                );
                this.exitCode = exit;
            }

            private static FakeProcess running() {
                return new FakeProcess("", new CompletableFuture<>());
            }

            private static FakeProcess exited(int code, String stdout) {
                return new FakeProcess(
                    stdout,
                    CompletableFuture.completedFuture(code)
                );
            }

            @Override
            public InputStream stdout() {
                return stdout;
            }

            @Override
            public InputStream stderr() {
                return stderr;
            }

            @Override
            public CompletableFuture<Integer> exitCode() {
                return exitCode;
            }

            @Override
            public void closeStdin() {
            }

            @Override
            public void killTree() {
                exitCode.complete(143);
            }
        }
    }
}
