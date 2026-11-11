package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptRecoveryContract;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BimLwRestrictedContainerProcessRunnerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void persistsStrictReadOnlyRecoveryEvidenceBeforeContainerStart()
        throws Exception {
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE
        );
        Path root = command.cidFile().getParent();
        Path quiescent = root.resolve(
            ".bim-lw-container-recovery-quiescent.v1"
        );
        byte[] expectedQuiescent = (
            "bim-lw-container-recovery-quiescent-v1\n"
                + "cleanup-marker-hash="
                + command.lifecycle().cleanupMarkerHash()
                + "\n"
        ).getBytes(StandardCharsets.US_ASCII);
        Files.write(quiescent, expectedQuiescent);
        Files.setPosixFilePermissions(
            quiescent,
            Set.of(PosixFilePermission.OWNER_READ)
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        AtomicBoolean observed = new AtomicBoolean();
        BimLwRestrictedContainerProcessRunner.ProcessFactory guarded = request -> {
            if (request.arguments().get(1).equals("run")) {
                Path armed = root.resolve(
                    ".bim-lw-container-recovery-armed.v1"
                );
                Path descriptor = root.resolve(
                    ".bim-lw-container-recovery-ifc-evidence.v1"
                );
                observed.set(
                    Files.isRegularFile(armed)
                        && Files.isRegularFile(descriptor)
                        && Files.getPosixFilePermissions(armed).equals(
                            Set.of(PosixFilePermission.OWNER_READ)
                        )
                        && Files.getPosixFilePermissions(descriptor).equals(
                            Set.of(PosixFilePermission.OWNER_READ)
                        )
                        && !Files.exists(
                            quiescent,
                            LinkOption.NOFOLLOW_LINKS
                        )
                );
            }
            return daemon.start(request);
        };
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                guarded,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class);
        assertThat(observed).isTrue();
        assertThat(root.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        )).doesNotExist();
        assertThat(quiescent).hasBinaryContent(expectedQuiescent);
        assertThat(Files.getPosixFilePermissions(quiescent)).containsExactly(
            PosixFilePermission.OWNER_READ
        );
    }

    @Test
    void rechecksOwnershipAfterDescriptorPersistenceBeforeRunLaunch()
        throws Exception {
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.present = false;
        AtomicInteger checks = new AtomicInteger();
        AtomicInteger hookRegistrations = new AtomicInteger();
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1),
                recordingHooks(hookRegistrations)
            );

        assertThatThrownBy(() -> runner.run(
            command,
            () -> checks.getAndIncrement() == 0
        ))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_LEASE_LOST");

        assertThat(checks).hasValue(2);
        assertThat(hookRegistrations).hasValue(0);
        assertThat(daemon.requests).noneMatch(request ->
            request.arguments().size() > 1
                && request.arguments().get(1).equals("run")
        );
        assertThat(command.cidFile().getParent().resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        )).doesNotExist();
        assertThat(command.cidFile().getParent().resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        )).isRegularFile();
    }

    @Test
    void refusesToLaunchWhenRecoveryEvidenceChangesAfterOwnershipRecheck()
        throws Exception {
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.present = false;
        AtomicInteger checks = new AtomicInteger();
        AtomicInteger hookRegistrations = new AtomicInteger();
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1),
                recordingHooks(hookRegistrations)
            );

        assertThatThrownBy(() -> runner.run(command, () -> {
            if (checks.incrementAndGet() == 2) {
                try {
                    Files.delete(command.cidFile().getParent().resolve(
                        BimLwRestrictedContainerRecoveryDescriptor
                            .ARMED_FILE_NAME
                    ));
                } catch (IOException failure) {
                    throw new AssertionError(failure);
                }
            }
            return true;
        }))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_CONTAINER_CLEANUP_FAILED");

        assertThat(checks).hasValue(2);
        assertThat(hookRegistrations).hasValue(0);
        assertThat(daemon.requests).noneMatch(request ->
            request.arguments().size() > 1
                && request.arguments().get(1).equals("run")
        );
        assertThat(command.cidFile().getParent().resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        )).isRegularFile();
        assertThat(command.cidFile().getParent().resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        )).doesNotExist();
    }

    @Test
    void descriptorPersistenceFailureStartsNoRuntimeOrControlProcess()
        throws Exception {
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE
        );
        Files.createDirectory(command.cidFile().getParent().resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        ));
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger hookRegistrations = new AtomicInteger();
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                request -> {
                    starts.incrementAndGet();
                    throw new AssertionError("persistence failure must not start processes");
                },
                runtimeIdentity(),
                Duration.ofSeconds(1),
                recordingHooks(hookRegistrations)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_FAILED");
        assertThat(starts).hasValue(0);
        assertThat(hookRegistrations).hasValue(0);
        assertThat(command.cidFile().getParent().resolve(
            BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
        )).doesNotExist();
    }

    @Test
    void shutdownHookTriggeredBeforeLaunchEvidenceGateStartsNoProcess()
        throws Exception {
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE
        );
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger registrations = new AtomicInteger();
        BimLwRestrictedContainerProcessRunner.ShutdownHookRegistry hooks =
            new BimLwRestrictedContainerProcessRunner.ShutdownHookRegistry() {
                @Override
                public void add(Thread hook) {
                    registrations.incrementAndGet();
                    hook.run();
                    throw new IllegalStateException("shutdown started");
                }

                @Override
                public void remove(Thread hook) {}
            };
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                request -> {
                    starts.incrementAndGet();
                    throw new AssertionError(
                        "prelaunch shutdown must not start any process"
                    );
                },
                runtimeIdentity(),
                Duration.ofSeconds(1),
                hooks
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_CONTAINER_SIGNAL_GUARD_FAILED");

        assertThat(registrations).hasValue(1);
        assertThat(starts).hasValue(0);
        assertThat(command.cidFile().getParent().resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        )).doesNotExist();
        assertThat(command.cidFile().getParent().resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        )).isRegularFile();
    }

    @Test
    void throttlesOwnershipProbeWhileTheContainerIsRunning() throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("ownership-throttle-output")
        );
        FakeProcess conversion = FakeProcess.running();
        BimLwRestrictedContainerProcessRunner runner = runner(
            conversion,
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        AtomicInteger ownershipChecks = new AtomicInteger();

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                outputRoot,
                outputRoot.resolve("evidence"),
                identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
                4096L,
                Set.of("manifest.json"),
                "output/evidence/manifest.json"
            ),
            () -> {
                if (ownershipChecks.incrementAndGet() == 1) {
                    CompletableFuture.delayedExecutor(
                        80L,
                        TimeUnit.MILLISECONDS
                    ).execute(() -> conversion.exitCode.complete(1));
                }
                return true;
            }
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_PROCESS_FAILED");

        assertThat(ownershipChecks).hasValue(4);
    }

    @Test
    void killsAndCleansTheExactContainerAsSoonAsOwnershipIsLost()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("ownership-lost-output")
        );
        FakeProcess conversion = FakeProcess.running();
        FakeProcess cleanup = FakeProcess.exited(0, new byte[0], new byte[0]);
        LifecycleDaemon daemon = new LifecycleDaemon(conversion, cleanup);
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(5)
            );
        AtomicInteger ownershipChecks = new AtomicInteger();

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
                outputRoot,
                outputRoot.resolve("candidate-package"),
                identity(BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE),
                4096L,
                Set.of("manifest.json"),
                "/output/candidate/manifest.json"
            ),
            () -> ownershipChecks.getAndIncrement() < 3
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_CONVERSION_LEASE_LOST");

        assertThat(ownershipChecks).hasValue(4);
        assertThat(conversion.killed.get()).isTrue();
        assertThat(daemon.requests).hasSize(7);
        BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest removal =
            daemon.requests.stream()
                .filter(request -> request.arguments().contains("rm"))
                .findFirst()
                .orElseThrow();
        assertThat(removal.arguments()).containsExactly(
            "/podman",
            "rm",
            "--force",
            "1".repeat(64)
        );
        assertThat(removal.environment())
            .containsExactlyInAnyOrderEntriesOf(runtimeIdentity().environment());
        assertThat(removal.discardOutput()).isFalse();
        assertThat(conversion.stdinClosed.get()).isTrue();
    }

    @Test
    void recoversADaemonCreatedContainerByExactNameWhenSpawnThrowsBeforeCidfile()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("missing-cidfile-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.writeCidFile = false;
        daemon.failRunLaunchAfterCreate = true;
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_PROCESS_FAILED");

        assertThat(command.cidFile()).doesNotExist();
        assertThat(daemon.requests)
            .extracting(request -> request.arguments().get(1))
            .containsExactly(
                "run",
                "inspect",
                "inspect",
                "rm",
                "ps",
                "ps",
                "ps"
            );
        assertThat(daemon.requests.get(1).arguments().getLast())
            .isEqualTo(command.containerName());
        assertThat(daemon.requests.get(2).arguments().getLast())
            .isEqualTo(LifecycleDaemon.ID);
        assertThat(daemon.requests.get(3).arguments()).containsExactly(
            "/podman",
            "rm",
            "--force",
            LifecycleDaemon.ID
        );
    }

    @Test
    void clearsAStalePrivateCidfileOnlyAfterItsExactIdAndNameAreAbsent()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("stale-cid-after-rm-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(125, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.present = false;
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_IFC_EVIDENCE_CONTAINER_IDENTITY_UNVERIFIED"
            );

        assertThat(command.cidFile()).doesNotExist();
        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
        assertThat(daemon.requests.stream()
            .map(BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest::arguments)
            .filter(arguments -> arguments.size() > 1)
            .filter(arguments -> arguments.get(1).equals("ps"))
            .toList())
            .anySatisfy(arguments -> assertThat(arguments)
                .contains("--filter=id=" + LifecycleDaemon.ID))
            .anySatisfy(arguments -> assertThat(arguments)
                .contains("--filter=name=" + command.containerName()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "runtime", "run", "rm", "name", "cid", "label", "image", "safety"
    })
    void rejectsForgedArgvBeforeStartingAnyHostProcess(String forgery)
        throws Exception {
        BimLwRestrictedContainerCommand legitimate = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE
        );
        List<String> forgedArguments = new ArrayList<>(
            legitimate.arguments()
        );
        switch (forgery) {
            case "runtime" -> forgedArguments.set(0, "/bin/sh");
            case "run" -> forgedArguments.set(1, "exec");
            case "rm" -> forgedArguments.remove("--rm");
            case "name" -> replaceStartingWith(
                forgedArguments,
                "--name=",
                "--name=foreign"
            );
            case "cid" -> replaceStartingWith(
                forgedArguments,
                "--cidfile=",
                "--cidfile=/tmp/foreign.cid"
            );
            case "label" -> replaceStartingWith(
                forgedArguments,
                "--label=" + BimLwRestrictedContainerLifecycle.ROLE_LABEL,
                "--label=" + BimLwRestrictedContainerLifecycle.ROLE_LABEL
                    + "=foreign"
            );
            case "image" -> forgedArguments.set(
                forgedArguments.indexOf(
                    legitimate.workerIdentity().imageReference()
                ),
                "registry.invalid/foreign@sha256:" + "9".repeat(64)
            );
            case "safety" -> forgedArguments.set(
                forgedArguments.indexOf("--network=none"),
                "--network=host"
            );
            default -> throw new AssertionError(forgery);
        }
        BimLwRestrictedContainerCommand forged =
            new BimLwRestrictedContainerCommand(
                legitimate.stage(),
                forgedArguments,
                legitimate.lifecycle(),
                legitimate.outputRoot(),
                legitimate.outputDirectory(),
                legitimate.manifestPath(),
                legitimate.maxOutputBytes(),
                legitimate.expectedOutputFiles(),
                legitimate.expectedStdoutManifest(),
                legitimate.workerIdentity()
            );
        AtomicInteger starts = new AtomicInteger();
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                request -> {
                    starts.incrementAndGet();
                    throw new AssertionError("forged argv reached ProcessFactory");
                },
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(forged, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_COMMAND_INVALID");
        assertThat(starts).hasValue(0);
    }

    @Test
    void containerCommandToStringRedactsArgvPathsAndIdentity() {
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
        );

        assertThat(command.toString())
            .contains("arguments=<redacted>", "lifecycle=<redacted>")
            .doesNotContain(
                command.outputRoot().toString(),
                command.cidFile().toString(),
                command.containerName(),
                command.workerIdentity().imageReference(),
                command.expectedStdoutManifest(),
                String.join(" ", command.arguments())
            );
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "source-label", "marker-label", "launch-nonce", "image", "name"
    })
    void refusesWrongAttestedIdentityWithoutRemovingTheForeignContainer(
        String mismatch
    ) throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("wrong-" + mismatch + "-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
            outputRoot,
            outputRoot.resolve("candidate-package"),
            identity(BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE),
            4096L,
            Set.of("manifest.json"),
            "/output/candidate-package/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        switch (mismatch) {
            case "source-label" -> daemon.sourceBindingDigest =
                "sha256:" + "9".repeat(64);
            case "marker-label" -> daemon.cleanupMarkerHash =
                "sha256:" + "7".repeat(64);
            case "launch-nonce" -> daemon.launchNonce =
                "sha256:" + "8".repeat(64);
            case "image" -> daemon.actualImage =
                "registry.invalid/foreign@sha256:" + "9".repeat(64);
            case "name" -> daemon.actualName = "foreign-container";
            default -> throw new AssertionError(mismatch);
        }
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_CONTAINER_IDENTITY_UNVERIFIED"
            );

        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
    }

    @Test
    void rejectsAnInexactNameFallbackEvenWhenTheDaemonReturnsAMatch()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("inexact-name-fallback-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.writeCidFile = false;
        daemon.actualName = command.containerName() + "-foreign";
        daemon.allowInexactNameLookupResponse = true;
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_IFC_EVIDENCE_CONTAINER_IDENTITY_UNVERIFIED"
            );

        assertThat(daemon.present).isTrue();
        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
    }

    @Test
    void leavesAStaleForeignDeterministicNameUntouched() throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("stale-foreign-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(125, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.writeCidFile = false;
        daemon.executionHash = "sha256:" + "9".repeat(64);
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_IFC_EVIDENCE_CONTAINER_IDENTITY_UNVERIFIED"
            );
        assertThat(daemon.present).isTrue();
        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
    }

    @Test
    void neverRemovesTheForeignIdWrittenIntoATamperedCidfile()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("wrong-cid-id-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        String foreignCid = "2".repeat(64);
        daemon.cidId = foreignCid;
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_IFC_EVIDENCE_CONTAINER_IDENTITY_UNVERIFIED"
            );

        List<String> removal = daemon.requests.stream()
            .map(BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest::arguments)
            .filter(arguments -> arguments.contains("rm"))
            .findFirst()
            .orElseThrow();
        assertThat(removal).contains(LifecycleDaemon.ID).doesNotContain(foreignCid);
    }

    @Test
    void refusesRemovalWhenTheAttestedIdentityChangesBeforeCleanup()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("identity-changed-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.changeSourceBindingAfterFirstInspect = true;
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_CONTAINER_IDENTITY_CHANGED");
        assertThat(daemon.present).isTrue();
        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
    }

    @Test
    void failsClosedWhenExactIdRemovalFails() throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("remove-failure-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(1, new byte[0], new byte[0])
        );
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_CONTAINER_CLEANUP_FAILED");
        assertThat(daemon.present).isTrue();
        assertThat(daemon.requests).noneMatch(request ->
            request.arguments().size() > 1
                && request.arguments().get(1).equals("ps")
        );
    }

    @ParameterizedTest
    @ValueSource(strings = { "id", "name", "marker" })
    void requiresIndependentIdNameAndMarkerAbsenceProofs(String stillVisible)
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("absence-" + stillVisible + "-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
            outputRoot,
            outputRoot.resolve("candidate-package"),
            identity(BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE),
            4096L,
            Set.of("manifest.json"),
            "/output/candidate-package/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.idVisibleAfterRemoval = stillVisible.equals("id");
        daemon.nameVisibleAfterRemoval = stillVisible.equals("name");
        daemon.markerVisibleAfterRemoval = stillVisible.equals("marker");
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_CONTAINER_ABSENCE_UNPROVEN"
            );
        long absenceQueries = daemon.requests.stream()
            .filter(request -> request.arguments().size() > 1)
            .filter(request -> request.arguments().get(1).equals("ps"))
            .count();
        assertThat(absenceQueries).isEqualTo(switch (stillVisible) {
            case "id" -> 1L;
            case "name" -> 2L;
            case "marker" -> 3L;
            default -> throw new AssertionError(stillVisible);
        });
        assertThat(command.cidFile().getParent().resolve(
            ".bim-lw-container-recovery-fragments-candidate.v1"
        )).exists();
        assertThat(command.cidFile().getParent().resolve(
            ".bim-lw-container-recovery-quiescent.v1"
        )).doesNotExist();
    }

    @Test
    void acceptsAutoRemovalOnlyAfterExactTripleAbsenceProof() throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("auto-remove-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(1, new byte[0], new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        daemon.autoRemoveBeforeCleanupReinspection = true;
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_PROCESS_FAILED");

        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
        assertThat(daemon.requests.stream()
            .filter(request -> request.arguments().size() > 1)
            .filter(request -> request.arguments().get(1).equals("ps")))
            .hasSize(3);
        assertThat(command.cidFile()).doesNotExist();
        assertThat(command.cidFile().getParent().resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        )).doesNotExist();
        assertThat(command.cidFile().getParent().resolve(
            ".bim-lw-container-recovery-quiescent.v1"
        )).exists();
    }

    @Test
    void interruptionUsesTheSameRevalidatedIdAndDualAbsenceCleanup()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("interrupt-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        FakeProcess conversion = FakeProcess.running();
        LifecycleDaemon daemon = new LifecycleDaemon(
            conversion,
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                daemon,
                runtimeIdentity(),
                Duration.ofSeconds(2)
            );
        AtomicReference<Throwable> observed = new AtomicReference<>();
        AtomicInteger ownershipChecks = new AtomicInteger();
        CompletableFuture<Void> runningAfterAttestation =
            new CompletableFuture<>();
        Thread worker = Thread.ofPlatform().start(() -> {
            try {
                runner.run(command, () -> {
                    if (ownershipChecks.incrementAndGet() >= 4) {
                        runningAfterAttestation.complete(null);
                    }
                    return true;
                });
            } catch (Throwable failure) {
                observed.set(failure);
            }
        });
        try {
            // Wait for the fixture handshake before triggering the interruption.
            // The runner's two-second execution budget is unchanged.
            runningAfterAttestation.get(5L, TimeUnit.SECONDS);

            worker.interrupt();
            worker.join(2_000L);

            assertThat(worker.isAlive()).isFalse();
            assertThat(observed.get())
                .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
                .hasMessage("BIM_LW_IFC_EVIDENCE_INTERRUPTED");
            assertThat(conversion.killed.get()).isTrue();
            assertThat(daemon.requests)
                .extracting(request -> request.arguments().get(1))
                .containsSubsequence("inspect", "rm", "ps", "ps");
        } finally {
            if (worker.isAlive()) {
                worker.interrupt();
                worker.join(2_000L);
            }
        }
    }

    @Test
    void holdsTheStableFenceFromFinalLaunchChecksThroughVisibleRuntime()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("launch-fence-visible-output")
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputRoot.resolve("evidence"),
            identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
            4096L,
            Set.of("manifest.json"),
            "output/evidence/manifest.json"
        );
        FakeProcess conversion = FakeProcess.running();
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                new LifecycleDaemon(
                    conversion,
                    FakeProcess.exited(0, new byte[0], new byte[0])
                ),
                runtimeIdentity(),
                Duration.ofSeconds(2)
            );
        CompletableFuture<Void> visible = new CompletableFuture<>();
        AtomicInteger ownershipChecks = new AtomicInteger();
        AtomicReference<Throwable> observed = new AtomicReference<>();
        Thread worker = Thread.ofPlatform().start(() -> {
            try {
                runner.run(command, () -> {
                    if (ownershipChecks.incrementAndGet() >= 4) {
                        visible.complete(null);
                    }
                    return true;
                });
            } catch (Throwable failure) {
                observed.set(failure);
            }
        });
        visible.get(1L, TimeUnit.SECONDS);

        BimLwV2LocalAttemptLaunchFence recoveryFence =
            new BimLwV2LocalAttemptLaunchFence(
                testUid(),
                Duration.ofMillis(80)
            );
        assertThatThrownBy(() -> recoveryFence.acquireForRecovery(
            command.cidFile().getParent(),
            command.lifecycle().cleanupMarkerHash()
        )).isInstanceOf(IOException.class)
            .hasMessageContaining("ACQUIRE_TIMEOUT");

        conversion.exitCode.complete(1);
        worker.join(2_000L);
        assertThat(worker.isAlive()).isFalse();
        assertThat(observed.get())
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_PROCESS_FAILED");
    }

    @Test
    void acceptsOnlyTheStrictIfcSuccessResultAndMatchingManifest()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("ifc-output")
        );
        Path outputDirectory = Files.createDirectory(
            outputRoot.resolve("evidence")
        );
        BimLwRestrictedWorkerIdentity identity = identity(
            BimLwRestrictedContainerStage.IFC_EVIDENCE
        );
        for (String name : Set.of(
            "model-metadata.json",
            "component-index.json",
            "quality-report.json"
        )) {
            Files.writeString(outputDirectory.resolve(name), "{}");
        }
        Files.writeString(
            outputDirectory.resolve("manifest.json"),
            """
            {
              "manifestSchemaVersion":"bim-lw-ifc-analysis/1",
              "profile":"IFC_OPEN_SHELL_ANALYSIS_V1",
              "stage":"IFC_ANALYSIS",
              "publicationState":"CANDIDATE_UNBOUND",
              "readyForBimView":false,
              "converter":{"workerBuildId":"%s"}
            }
            """.formatted(identity.bakedWorkerBuildId())
        );
        byte[] stdout = (
            "{\"manifest\":\"output/evidence/manifest.json\"," +
                "\"profile\":\"IFC_OPEN_SHELL_ANALYSIS_V1\"," +
                "\"status\":\"SUCCEEDED\"}\n"
        ).getBytes(StandardCharsets.UTF_8);
        FakeProcess conversion = FakeProcess.exited(0, stdout, new byte[0]);
        BimLwRestrictedContainerProcessRunner runner = runner(
            conversion,
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.IFC_EVIDENCE,
            outputRoot,
            outputDirectory,
            identity,
            4096L,
            Set.of(
                "manifest.json",
                "model-metadata.json",
                "component-index.json",
                "quality-report.json"
            ),
            "output/evidence/manifest.json"
        );

        BimLwRestrictedContainerProcessOutput result = runner.run(
            command,
            () -> true
        );

        assertThat(result.stage())
            .isEqualTo(BimLwRestrictedContainerStage.IFC_EVIDENCE);
        assertThat(result.workerIdentity()).isEqualTo(identity);
        assertThat(result.stdout()).containsExactly(stdout);
        assertThat(conversion.stdinClosed.get()).isTrue();
        assertThat(outputDirectory).isDirectory();
    }

    @Test
    void preservesOneAllowlistedFinalIfcRejectionWithoutLeakingItsMessage()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("ifc-rejected-output")
        );
        byte[] stdout = (
            "{\"errorCode\":\"IFC_HEADER_INVALID\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\"}\n"
        ).getBytes(StandardCharsets.UTF_8);
        BimLwRestrictedContainerProcessRunner runner = runner(
            FakeProcess.exited(2, stdout, new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                outputRoot,
                outputRoot.resolve("evidence"),
                identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
                4096L,
                Set.of("manifest.json"),
                "output/evidence/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_IFC_HEADER_INVALID")
            .hasMessageNotContaining("sensitive")
            .hasMessageNotContaining("path");
    }

    @Test
    void rejectsAnUnknownIfcFailureCodeAsOneSanitizedProcessFailure()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("ifc-unknown-rejection-output")
        );
        byte[] stdout = (
            "{\"errorCode\":\"../../INJECTED\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\"}\n"
        ).getBytes(StandardCharsets.UTF_8);
        BimLwRestrictedContainerProcessRunner runner = runner(
            FakeProcess.exited(2, stdout, new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                outputRoot,
                outputRoot.resolve("evidence"),
                identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
                4096L,
                Set.of("manifest.json"),
                "output/evidence/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_PROCESS_FAILED")
            .hasMessageNotContaining("INJECTED")
            .hasMessageNotContaining("sensitive")
            .hasMessageNotContaining("path");
    }

    @Test
    void rejectsMalformedIfcFailureJsonAsOneSanitizedProcessFailure()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("ifc-malformed-rejection-output")
        );
        byte[] stdout = (
            "{\"errorCode\":\"IFC_HEADER_INVALID\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\",\"status\":\"FAILED\"}\n"
        ).getBytes(StandardCharsets.UTF_8);
        BimLwRestrictedContainerProcessRunner runner = runner(
            FakeProcess.exited(2, stdout, new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                outputRoot,
                outputRoot.resolve("evidence"),
                identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
                4096L,
                Set.of("manifest.json"),
                "output/evidence/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_PROCESS_FAILED")
            .hasMessageNotContaining("sensitive")
            .hasMessageNotContaining("path");
    }

    @Test
    void doesNotTreatAnAllowlistedIfcCodeOnExitOneAsFinal()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("ifc-exit-one-output")
        );
        byte[] stdout = (
            "{\"errorCode\":\"IFC_HEADER_INVALID\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\"}\n"
        ).getBytes(StandardCharsets.UTF_8);
        BimLwRestrictedContainerProcessRunner runner = runner(
            FakeProcess.exited(1, stdout, new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                outputRoot,
                outputRoot.resolve("evidence"),
                identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
                4096L,
                Set.of("manifest.json"),
                "output/evidence/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_PROCESS_FAILED")
            .hasMessageNotContaining("sensitive")
            .hasMessageNotContaining("path");
    }

    @Test
    void preservesOneAllowlistedFinalFragmentsRejectionWithoutLeakingItsMessage()
        throws Exception {
        assertFragmentsFailureCodePreserved(
            "CANDIDATE_INTEGRITY_REJECTED"
        );
    }

    @Test
    void preservesTheFragmentsWorkerInputRejectionAsFinal()
        throws Exception {
        assertFragmentsFailureCodePreserved("WORKER_INPUT_REJECTED");
    }

    @Test
    void preservesACompletedWorkerRejectionWhenTheFirstInspectTimesOut()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("fragments-control-timeout-output")
        );
        byte[] stdout = (
            "{\"errorCode\":\"WORKER_INPUT_REJECTED\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\"}\n"
        ).getBytes(StandardCharsets.UTF_8);
        LifecycleDaemon daemon = new LifecycleDaemon(
            FakeProcess.exited(2, stdout, new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        AtomicBoolean firstInspect = new AtomicBoolean(true);
        BimLwRestrictedContainerProcessRunner.ProcessFactory slowInspect =
            request -> {
                if (
                    request.arguments().size() > 1
                        && request.arguments().get(1).equals("inspect")
                        && firstInspect.getAndSet(false)
                ) return FakeProcess.running();
                return daemon.start(request);
            };
        BimLwRestrictedContainerProcessRunner runner =
            new BimLwRestrictedContainerProcessRunner(
                slowInspect,
                runtimeIdentity(),
                Duration.ofSeconds(1)
            );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
                outputRoot,
                outputRoot.resolve("candidate-package"),
                identity(BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE),
                4096L,
                Set.of("manifest.json"),
                "/output/candidate-package/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_WORKER_INPUT_REJECTED"
            )
            .hasMessageNotContaining("sensitive")
            .hasMessageNotContaining("path");
    }

    @Test
    void preservesTheFragmentsCandidateOutputRejectionAsFinal()
        throws Exception {
        assertFragmentsFailureCodePreserved("CANDIDATE_OUTPUT_REJECTED");
    }

    private void assertFragmentsFailureCodePreserved(String errorCode)
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve(
                "fragments-rejected-output-" + errorCode
            )
        );
        byte[] stdout = (
            "{\"errorCode\":\"" + errorCode + "\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\"}\n"
        ).getBytes(StandardCharsets.UTF_8);
        BimLwRestrictedContainerProcessRunner runner = runner(
            FakeProcess.exited(2, stdout, new byte[0]),
            FakeProcess.exited(0, new byte[0], new byte[0])
        );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
                outputRoot,
                outputRoot.resolve("candidate-package"),
                identity(BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE),
                4096L,
                Set.of("manifest.json"),
                "/output/candidate-package/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_" + errorCode
            )
            .hasMessageNotContaining("sensitive")
            .hasMessageNotContaining("path");
    }

    @Test
    void doesNotTreatFragmentsWorkerFailedOnExitOneAsFinal()
        throws Exception {
        assertFragmentsProcessFailure(
            "exit-one",
            1,
            "{\"errorCode\":\"WORKER_FAILED\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\"}\n"
        );
    }

    @Test
    void rejectsAnUnknownFragmentsFailureCodeAsOneSanitizedProcessFailure()
        throws Exception {
        assertFragmentsProcessFailure(
            "unknown-code",
            2,
            "{\"errorCode\":\"../../INJECTED\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\"}\n"
        );
    }

    @Test
    void rejectsDuplicateFragmentsFailureFieldsAsOneSanitizedProcessFailure()
        throws Exception {
        assertFragmentsProcessFailure(
            "duplicate-field",
            2,
            "{\"errorCode\":\"WORKER_INPUT_REJECTED\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\",\"status\":\"FAILED\"}\n"
        );
    }

    @Test
    void rejectsMalformedFragmentsFailureJsonAsOneSanitizedProcessFailure()
        throws Exception {
        assertFragmentsProcessFailure(
            "malformed-json",
            2,
            "{\"errorCode\":\"WORKER_INPUT_REJECTED\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\""
        );
    }

    @Test
    void rejectsExtraFragmentsFailureFieldsAsOneSanitizedProcessFailure()
        throws Exception {
        assertFragmentsProcessFailure(
            "extra-field",
            2,
            "{\"errorCode\":\"WORKER_INPUT_REJECTED\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\",\"path\":\"/private/model.ifc\"}\n"
        );
    }

    @Test
    void rejectsMissingFragmentsFailureFieldsAsOneSanitizedProcessFailure()
        throws Exception {
        assertFragmentsProcessFailure(
            "missing-field",
            2,
            "{\"errorCode\":\"WORKER_INPUT_REJECTED\"," +
                "\"status\":\"FAILED\"}\n"
        );
    }

    @Test
    void rejectsTrailingFragmentsFailureJsonAsOneSanitizedProcessFailure()
        throws Exception {
        assertFragmentsProcessFailure(
            "trailing-json",
            2,
            "{\"errorCode\":\"WORKER_INPUT_REJECTED\"," +
                "\"message\":\"sensitive physical path\"," +
                "\"status\":\"FAILED\"}\n" +
                "{\"status\":\"FAILED\"}\n"
        );
    }

    private void assertFragmentsProcessFailure(
        String caseName,
        int exitCode,
        String stdoutJson
    )
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve(
                "fragments-process-failed-output-" + caseName
            )
        );
        // These cases verify error classification, not deadlines. Leave time for
        // local recovery evidence and cleanup without masking the asserted error.
        BimLwRestrictedContainerProcessRunner runner = new BimLwRestrictedContainerProcessRunner(
            new LifecycleDaemon(
                FakeProcess.exited(
                    exitCode,
                    stdoutJson.getBytes(StandardCharsets.UTF_8),
                    new byte[0]
                ),
                FakeProcess.exited(0, new byte[0], new byte[0])
            ),
            runtimeIdentity(),
            Duration.ofSeconds(10)
        );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
                outputRoot,
                outputRoot.resolve("candidate-package"),
                identity(BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE),
                4096L,
                Set.of("manifest.json"),
                "/output/candidate-package/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_CONVERSION_PROCESS_FAILED")
            .hasMessageNotContaining("INJECTED")
            .hasMessageNotContaining("sensitive")
            .hasMessageNotContaining("path");
    }

    @Test
    void rejectsAMismatchedFragmentsWorkerIdentityAndRemovesNewOutput()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("fragments-output")
        );
        Path outputDirectory = Files.createDirectory(
            outputRoot.resolve("candidate-package")
        );
        BimLwRestrictedWorkerIdentity identity = identity(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
        );
        Files.writeString(
            outputDirectory.resolve("manifest.json"),
            """
            {
              "manifestSchemaVersion":"bim-lw-artifact-set/1",
              "profile":"BIM_VIEW",
              "publicationState":"CANDIDATE_UNBOUND",
              "readyForBimView":false,
              "converter":{"workerBuildId":"sha256:%s"}
            }
            """.formatted("c".repeat(64))
        );
        byte[] stdout = (
            "{\"manifestPath\":\"/output/candidate-package/manifest.json\"," +
                "\"publicationState\":\"CANDIDATE_UNBOUND\"," +
                "\"readyForBimView\":false}\n"
        ).getBytes(StandardCharsets.UTF_8);
        FakeProcess conversion = FakeProcess.exited(0, stdout, new byte[0]);
        BimLwRestrictedContainerProcessRunner runner = runner(
            conversion,
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
            outputRoot,
            outputDirectory,
            identity,
            4096L,
            Set.of("manifest.json"),
            "/output/candidate-package/manifest.json"
        );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_INTEGRITY_MISMATCH"
            );

        assertThat(outputDirectory).doesNotExist();
        assertThat(outputRoot).isEmptyDirectory();
    }

    @Test
    void acceptsTheCurrentFragmentsCliProtocolAndBimViewManifest()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("fragments-success-output")
        );
        Path outputDirectory = Files.createDirectory(
            outputRoot.resolve("candidate-package")
        );
        BimLwRestrictedWorkerIdentity identity = identity(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
        );
        Files.writeString(
            outputDirectory.resolve("manifest.json"),
            """
            {
              "manifestSchemaVersion":"bim-lw-artifact-set/1",
              "profile":"BIM_VIEW",
              "publicationState":"CANDIDATE_UNBOUND",
              "readyForBimView":false,
              "converter":{"workerBuildId":"%s"}
            }
            """.formatted(identity.bakedWorkerBuildId())
        );
        byte[] stdout = (
            "{\"manifestPath\":\"/output/candidate-package/manifest.json\"," +
                "\"publicationState\":\"CANDIDATE_UNBOUND\"," +
                "\"readyForBimView\":false}\n"
        ).getBytes(StandardCharsets.UTF_8);
        FakeProcess conversion = FakeProcess.exited(0, stdout, new byte[0]);
        BimLwRestrictedContainerProcessRunner runner = runner(
            conversion,
            FakeProcess.exited(0, new byte[0], new byte[0])
        );

        BimLwRestrictedContainerProcessOutput result = runner.run(
            command(
                BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
                outputRoot,
                outputDirectory,
                identity,
                4096L,
                Set.of("manifest.json"),
                "/output/candidate-package/manifest.json"
            ),
            () -> true
        );

        assertThat(result.workerIdentity()).isEqualTo(identity);
        assertThat(result.stdout()).containsExactly(stdout);
        assertThat(outputDirectory).isDirectory();
    }

    @Test
    void killsAWorkerBeforeExitWhenItsLiveOutputExceedsTheTotalBudget()
        throws Exception {
        long outputBudget = 64L * 1024 * 1024;
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("bounded-output")
        );
        Path staging = Files.createDirectory(
            outputRoot.resolve(".candidate-package.staging-test")
        );
        try (var output = Files.newByteChannel(
            staging.resolve("huge.bin"),
            Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        )) {
            output.position(outputBudget);
            output.write(ByteBuffer.wrap(new byte[] { 1 }));
        }
        FakeProcess conversion = FakeProcess.running();
        BimLwRestrictedContainerProcessRunner runner = runner(
            conversion,
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        BimLwRestrictedWorkerIdentity identity = identity(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE
        );
        BimLwRestrictedContainerCommand command = command(
            BimLwRestrictedContainerStage.FRAGMENTS_CANDIDATE,
            outputRoot,
            outputRoot.resolve("candidate-package"),
            identity,
            outputBudget,
            Set.of("manifest.json"),
            "/output/candidate-package/manifest.json"
        );

        assertThatThrownBy(() -> runner.run(command, () -> true))
            .isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage(
                "BIM_LW_FRAGMENTS_CONVERSION_OUTPUT_LIMIT_EXCEEDED"
            );

        assertThat(conversion.killed.get()).isTrue();
        assertThat(outputRoot).isEmptyDirectory();
    }

    @Test
    void rejectsAnIfcWorkerThatWritesAnUnapprovedRootEntryWhileRunning()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("ifc-unapproved-output")
        );
        Files.createDirectory(outputRoot.resolve(".bim-lw-input.attack"));
        FakeProcess conversion = FakeProcess.running();
        BimLwRestrictedContainerProcessRunner runner = runner(
            conversion,
            FakeProcess.exited(0, new byte[0], new byte[0])
        );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                outputRoot,
                outputRoot.resolve("evidence"),
                identity(BimLwRestrictedContainerStage.IFC_EVIDENCE),
                4096L,
                Set.of("manifest.json"),
                "output/evidence/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_OUTPUT_INVALID");

        assertThat(conversion.killed.get()).isTrue();
    }

    @Test
    void rejectsStdoutBeyondTheFixedJsonBudgetWithoutExposingIt()
        throws Exception {
        Path outputRoot = Files.createDirectory(
            temporaryDirectory.resolve("stdout-limit-output")
        );
        FakeProcess conversion = FakeProcess.exited(
            0,
            new byte[BimLwRestrictedContainerProcessRunner.MAX_STDOUT_BYTES + 1],
            new byte[0]
        );
        BimLwRestrictedContainerProcessRunner runner = runner(
            conversion,
            FakeProcess.exited(0, new byte[0], new byte[0])
        );
        BimLwRestrictedWorkerIdentity identity = identity(
            BimLwRestrictedContainerStage.IFC_EVIDENCE
        );

        assertThatThrownBy(() -> runner.run(
            command(
                BimLwRestrictedContainerStage.IFC_EVIDENCE,
                outputRoot,
                outputRoot.resolve("evidence"),
                identity,
                4096L,
                Set.of("manifest.json"),
                "output/evidence/manifest.json"
            ),
            () -> true
        )).isInstanceOf(BimLwRestrictedContainerRuntimeException.class)
            .hasMessage("BIM_LW_IFC_EVIDENCE_STDOUT_LIMIT_EXCEEDED");

        assertThat(outputRoot).isEmptyDirectory();
    }

    private BimLwRestrictedContainerCommand command(
        BimLwRestrictedContainerStage stage
    ) {
        String outputName = stage
                == BimLwRestrictedContainerStage.IFC_EVIDENCE
            ? "evidence"
            : "candidate-package";
        return command(
            stage,
            temporaryDirectory,
            temporaryDirectory.resolve(outputName),
            identity(stage),
            4096L,
            Set.of("manifest.json"),
            stage == BimLwRestrictedContainerStage.IFC_EVIDENCE
                ? "output/evidence/manifest.json"
                : "/output/candidate-package/manifest.json"
        );
    }

    private BimLwRestrictedContainerCommand command(
        BimLwRestrictedContainerStage stage,
        Path outputRoot,
        Path outputDirectory,
        BimLwRestrictedWorkerIdentity identity,
        long maxOutputBytes,
        Set<String> expectedOutputFiles,
        String expectedStdoutManifest
    ) {
        Path attemptRoot = temporaryDirectory.toAbsolutePath().normalize();
        String cleanupMarkerHash = ensureCleanupMarker(attemptRoot);
        BimLwRestrictedContainerLifecycle lifecycle =
            new BimLwRestrictedContainerLifecycle(
                Path.of("/podman"),
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                "exact-container-name",
                attemptRoot.resolve(".exact-container-name.cid"),
                "sha256:" + "d".repeat(64),
                "sha256:" + "d".repeat(64),
                "sha256:" + "e".repeat(64),
                cleanupMarkerHash,
                "conversion",
                stage == BimLwRestrictedContainerStage.IFC_EVIDENCE
                    ? "ifc-evidence"
                    : "fragments-candidate",
                identity.imageReference(),
                identity.imageDigest()
            );
        List<String> arguments = new java.util.ArrayList<>();
        arguments.add("/podman");
        arguments.add("run");
        arguments.add("--rm");
        arguments.add("--name=" + lifecycle.containerName());
        arguments.add("--cidfile=" + lifecycle.cidFile());
        arguments.addAll(lifecycle.labelArguments());
        arguments.addAll(List.of(
            "--pull=never",
            "--network=none",
            "--http-proxy=false",
            "--read-only",
            "--ipc=none",
            "--cap-drop=ALL",
            "--security-opt=no-new-privileges",
            "--userns=keep-id",
            "--user=" + testUid() + ":" + testGid(),
            "--pids-limit=256",
            "--cpus=4",
            "--memory=8192m",
            "--memory-swap=8192m",
            "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=2048m",
            "--ulimit=nofile=4096:4096",
            "--ulimit=fsize=4294967296:4294967296",
            "--env=HOME=/tmp",
            "--env=TMPDIR=/tmp"
        ));
        Path source = attemptRoot.resolve("input/source.ifc");
        if (stage == BimLwRestrictedContainerStage.IFC_EVIDENCE) {
            arguments.addAll(List.of(
                "--env=PYTHONDONTWRITEBYTECODE=1",
                "--env=PYTHONUNBUFFERED=1",
                "--mount=type=bind,src=" + source
                    + ",dst=/attempt/input/source.ifc,ro=true",
                "--mount=type=bind,src=" + outputRoot
                    + ",dst=/attempt/output",
                "--entrypoint=zhuoyu-ifc-evidence",
                identity.imageReference(),
                "--attempt-root",
                "/attempt",
                "--source",
                "input/source.ifc",
                "--output",
                "output/evidence",
                "--worker-build-id",
                identity.bakedWorkerBuildId()
            ));
        } else {
            arguments.addAll(List.of(
                "--env=NODE_OPTIONS=--max-old-space-size=6144",
                "--mount=type=bind,src=" + source
                    + ",dst=/input/source.ifc,ro=true",
                "--mount=type=bind,src=" + attemptRoot.resolve("evidence")
                    + ",dst=/evidence,ro=true",
                "--mount=type=bind,src=" + outputRoot + ",dst=/output",
                identity.imageReference(),
                "/app/dist/src/candidate-bootstrap.js",
                "--input",
                "/input/source.ifc",
                "--evidence",
                "/evidence",
                "--output",
                "/output/candidate-package",
                "--worker-build-id",
                identity.imageDigest(),
                "--ifc-image-digest",
                "sha256:" + "c".repeat(64),
                "--model-id",
                "model-opaque-001"
            ));
        }
        return new BimLwRestrictedContainerCommand(
            stage,
            arguments,
            lifecycle,
            outputRoot,
            outputDirectory,
            outputDirectory.resolve("manifest.json"),
            maxOutputBytes,
            expectedOutputFiles,
            expectedStdoutManifest,
            identity
        );
    }

    private static String ensureCleanupMarker(Path attemptRoot) {
        try {
            Path marker = attemptRoot.resolve(".bim-lw-cleanup");
            if (!Files.exists(marker)) {
                String nonce = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                        (attemptRoot + ":" + Files.readAttributes(
                            attemptRoot,
                            BasicFileAttributes.class,
                            LinkOption.NOFOLLOW_LINKS
                        ).fileKey()).getBytes(StandardCharsets.UTF_8)
                    )
                );
                Files.writeString(
                    marker,
                    nonce,
                    StandardCharsets.US_ASCII,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
                );
                Files.setPosixFilePermissions(
                    marker,
                    Set.of(PosixFilePermission.OWNER_READ)
                );
            }
            String markerHash = "sha256:" + HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    Files.readAllBytes(marker)
                )
            );
            Path prelaunch = attemptRoot.resolve(
                BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
            );
            byte[] expected =
                BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(markerHash);
            if (!Files.exists(prelaunch)) {
                Files.write(
                    prelaunch,
                    expected,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
                );
                Files.setPosixFilePermissions(
                    prelaunch,
                    Set.of(PosixFilePermission.OWNER_READ)
                );
            }
            long uid = ((Number) Files.getAttribute(
                attemptRoot,
                "unix:uid",
                LinkOption.NOFOLLOW_LINKS
            )).longValue();
            new BimLwV2LocalAttemptLaunchFence(
                uid,
                Duration.ofSeconds(1)
            ).initialize(attemptRoot, markerHash);
            return markerHash;
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private BimLwRestrictedWorkerIdentity identity(
        BimLwRestrictedContainerStage stage
    ) {
        return new BimLwRestrictedWorkerIdentity(
            "registry.invalid/worker@sha256:" + "a".repeat(64),
            "sha256:" + "a".repeat(64),
            stage == BimLwRestrictedContainerStage.IFC_EVIDENCE
                ? "git-" + "b".repeat(40)
                : "sha256:" + "a".repeat(64)
        );
    }

    private BimLwRestrictedContainerProcessRunner runner(
        FakeProcess conversion,
        FakeProcess cleanup
    ) throws Exception {
        return new BimLwRestrictedContainerProcessRunner(
            new LifecycleDaemon(conversion, cleanup),
            runtimeIdentity(),
            Duration.ofSeconds(1)
        );
    }

    private static void replaceStartingWith(
        List<String> arguments,
        String prefix,
        String replacement
    ) {
        int index = java.util.stream.IntStream.range(0, arguments.size())
            .filter(candidate -> arguments.get(candidate).startsWith(prefix))
            .findFirst()
            .orElseThrow();
        arguments.set(index, replacement);
    }

    private BimFragmentsProbeHostRuntimeIdentity runtimeIdentity()
        throws Exception {
        Path home = temporaryDirectory.resolve("host-home");
        Path runtime = temporaryDirectory.resolve("host-runtime");
        Files.createDirectories(home);
        Files.createDirectories(runtime);
        return new BimFragmentsProbeHostRuntimeIdentity(
            testUid(),
            testGid(),
            home,
            runtime
        );
    }

    private long testUid() {
        try {
            return ((Number) Files.getAttribute(
                temporaryDirectory,
                "unix:uid",
                LinkOption.NOFOLLOW_LINKS
            )).longValue();
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private long testGid() {
        try {
            return ((Number) Files.getAttribute(
                temporaryDirectory,
                "unix:gid",
                LinkOption.NOFOLLOW_LINKS
            )).longValue();
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private static BimLwRestrictedContainerProcessRunner.ShutdownHookRegistry
        recordingHooks(AtomicInteger registrations) {
        return new BimLwRestrictedContainerProcessRunner
            .ShutdownHookRegistry() {
                @Override
                public void add(Thread hook) {
                    registrations.incrementAndGet();
                }

                @Override
                public void remove(Thread hook) {}
            };
    }

    private static final class FakeProcess
        implements BimLwRestrictedContainerProcessRunner.ManagedProcess {

        private final InputStream stdout;
        private final InputStream stderr;
        private final CompletableFuture<Integer> exitCode;
        private final AtomicBoolean killed = new AtomicBoolean();
        private final AtomicBoolean stdinClosed = new AtomicBoolean();

        private FakeProcess(
            InputStream stdout,
            InputStream stderr,
            CompletableFuture<Integer> exitCode
        ) {
            this.stdout = stdout;
            this.stderr = stderr;
            this.exitCode = exitCode;
        }

        static FakeProcess running() {
            return new FakeProcess(
                new ByteArrayInputStream(new byte[0]),
                new ByteArrayInputStream(new byte[0]),
                new CompletableFuture<>()
            );
        }

        static FakeProcess exited(int code, byte[] stdout, byte[] stderr) {
            return new FakeProcess(
                new ByteArrayInputStream(stdout),
                new ByteArrayInputStream(stderr),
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
            stdinClosed.set(true);
        }

        @Override
        public void killTree() {
            killed.set(true);
        }
    }

    private final class LifecycleDaemon
        implements BimLwRestrictedContainerProcessRunner.ProcessFactory {

        private static final String ID = "1".repeat(64);

        private final FakeProcess conversion;
        private final FakeProcess removal;
        private final CopyOnWriteArrayList<
            BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest
        > requests = new CopyOnWriteArrayList<>();
        private volatile List<String> runArguments = List.of();
        private volatile boolean present = true;
        private boolean writeCidFile = true;
        private boolean failRunLaunchAfterCreate;
        private boolean allowInexactNameLookupResponse;
        private String cidId = ID;
        private String actualId = ID;
        private String actualName;
        private String actualImage;
        private String executionHash;
        private String launchNonce;
        private String role;
        private String purpose;
        private String sourceBindingDigest;
        private String cleanupMarkerHash;
        private String expectedImageDigest;
        private boolean idVisibleAfterRemoval;
        private boolean nameVisibleAfterRemoval;
        private boolean markerVisibleAfterRemoval;
        private boolean autoRemoveBeforeCleanupReinspection;
        private boolean changeSourceBindingAfterFirstInspect;
        private final AtomicInteger inspections = new AtomicInteger();

        private LifecycleDaemon(FakeProcess conversion, FakeProcess removal) {
            this.conversion = conversion;
            this.removal = removal;
        }

        @Override
        public BimLwRestrictedContainerProcessRunner.ManagedProcess start(
            BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest request
        ) throws Exception {
            requests.add(request);
            List<String> arguments = request.arguments();
            String operation = arguments.size() > 1 ? arguments.get(1) : "";
            return switch (operation) {
                case "run" -> startRun(arguments);
                case "inspect" -> inspect(arguments);
                case "rm" -> remove();
                case "ps" -> list(arguments);
                default -> throw new AssertionError(
                    "unexpected lifecycle operation: " + operation
                );
            };
        }

        private FakeProcess startRun(List<String> arguments) throws Exception {
            runArguments = List.copyOf(arguments);
            if (writeCidFile) {
                Files.writeString(
                    Path.of(option(arguments, "--cidfile=")),
                    cidId + "\n"
                );
            }
            if (failRunLaunchAfterCreate) {
                throw new IOException("simulated daemon/client cidfile race");
            }
            return conversion;
        }

        private FakeProcess inspect(List<String> arguments) {
            if (
                autoRemoveBeforeCleanupReinspection
                    && inspections.get() > 0
            ) {
                present = false;
            }
            if (!present) return FakeProcess.exited(1, new byte[0], new byte[0]);
            String name = value(actualName, option(runArguments, "--name="));
            String target = arguments.getLast();
            if (
                !target.equals(actualId)
                    && !target.equals(name)
                    && !allowInexactNameLookupResponse
            ) {
                return FakeProcess.exited(1, new byte[0], new byte[0]);
            }
            int inspection = inspections.incrementAndGet();
            String output = String.join(
                "\t",
                actualId,
                "/" + name,
                value(actualImage, imageReference(runArguments)),
                value(executionHash, label(
                    BimLwRestrictedContainerLifecycle.EXECUTION_HASH_LABEL
                )),
                value(launchNonce, label(
                    BimLwRestrictedContainerLifecycle.LAUNCH_NONCE_LABEL
                )),
                value(role, label(BimLwRestrictedContainerLifecycle.ROLE_LABEL)),
                value(purpose, label(
                    BimLwRestrictedContainerLifecycle.PURPOSE_LABEL
                )),
                changeSourceBindingAfterFirstInspect && inspection > 1
                    ? "sha256:" + "9".repeat(64)
                    : value(sourceBindingDigest, label(
                        BimLwRestrictedContainerLifecycle.SOURCE_BINDING_LABEL
                    )),
                value(cleanupMarkerHash, label(
                    BimLwRestrictedContainerLifecycle.CLEANUP_MARKER_HASH_LABEL
                )),
                value(expectedImageDigest, label(
                    BimLwRestrictedContainerLifecycle.EXPECTED_IMAGE_LABEL
                ))
            ) + "\n";
            return FakeProcess.exited(
                0,
                output.getBytes(StandardCharsets.UTF_8),
                new byte[0]
            );
        }

        private FakeProcess remove() {
            if (removal.exitCode().join() == 0) present = false;
            return removal;
        }

        private FakeProcess list(List<String> arguments) {
            String filter = option(arguments, "--filter=");
            boolean visible = present
                || (filter.startsWith("id=") && idVisibleAfterRemoval)
                || (filter.startsWith("name=") && nameVisibleAfterRemoval)
                || (filter.startsWith("label=") && markerVisibleAfterRemoval);
            String output = visible
                ? actualId + "\t" + value(
                    actualName,
                    option(runArguments, "--name=")
                ) + "\n"
                : "";
            return FakeProcess.exited(
                0,
                output.getBytes(StandardCharsets.UTF_8),
                new byte[0]
            );
        }

        private String label(String key) {
            return option(runArguments, "--label=" + key + "=");
        }

        private static String imageReference(List<String> arguments) {
            return arguments.stream()
                .filter(argument -> !argument.startsWith("--"))
                .filter(argument -> argument.contains("@sha256:"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                    "missing digest-pinned worker image"
                ));
        }

        private static String option(List<String> arguments, String prefix) {
            return arguments.stream()
                .filter(argument -> argument.startsWith(prefix))
                .map(argument -> argument.substring(prefix.length()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                    "missing lifecycle argument " + prefix
                ));
        }

        private static String value(String override, String fallback) {
            return override == null ? fallback : override;
        }
    }
}
