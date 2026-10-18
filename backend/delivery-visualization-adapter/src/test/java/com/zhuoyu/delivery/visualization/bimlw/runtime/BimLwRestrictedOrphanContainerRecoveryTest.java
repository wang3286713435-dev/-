package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptLaunchFence;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2LocalAttemptCleanupRecoveryPort;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2LocalAttemptCleanupService;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2OrphanContainerRecoveryPort;
import java.io.ByteArrayInputStream;
import java.io.IOException;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BimLwRestrictedOrphanContainerRecoveryTest {

    private static final String ID = "1".repeat(64);

    @TempDir
    Path temporaryDirectory;

    @Test
    void recoversByDeterministicExactNameWhenCidWasNeverWritten()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        BimLwRestrictedOrphanContainerRecovery recovery =
            fixture.recovery(daemon);

        var decision = recover(recovery,
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.safe()
        );
        assertThat(daemon.requests)
            .extracting(request -> request.arguments().get(1))
            .containsExactly("ps", "inspect", "inspect", "rm", "ps", "ps", "ps");
        assertThat(daemon.requests.get(1).arguments().getLast())
            .isEqualTo(fixture.lifecycle.containerName());
        assertThat(daemon.requests.get(3).arguments())
            .containsExactly(
                fixture.runtimeExecutable.toString(),
                "rm",
                "--force",
                ID
            );
    }

    @ParameterizedTest(name = "recovers restricted fragments role {0}")
    @ValueSource(strings = {"fragments-candidate", "fragments-probe"})
    void recoversFragmentsRolesAndRetainsDescriptorEvidence(String role)
        throws Exception {
        Fixture fixture = new Fixture(role);
        Path descriptor = fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-" + role + ".v1"
        );
        Path quiescent = fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        );
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.safe()
        );
        assertThat(daemon.requests.stream()
            .filter(request -> request.arguments().contains("rm")))
            .singleElement();
        assertThat(descriptor).isRegularFile();
        assertThat(quiescent).doesNotExist();
    }

    @ParameterizedTest(name = "retains conflicting recovery evidence for {0}")
    @ValueSource(strings = {"fragments-candidate", "fragments-probe"})
    void retainsFragmentsRoleEvidenceWhenQuiescenceConflictsWithDescriptor(
        String role
    ) throws Exception {
        Fixture fixture = new Fixture(role);
        Path descriptor = fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-" + role + ".v1"
        );
        Path quiescent = fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        );
        Files.write(
            quiescent,
            BimLwRestrictedContainerRecoveryDescriptor.quiescentBytes(
                fixture.lifecycle
            )
        );
        Files.setPosixFilePermissions(
            quiescent,
            PosixFilePermissions.fromString("r--------")
        );
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_STATE_CONFLICT"
            )
        );
        assertThat(daemon.requests).isEmpty();
        assertThat(descriptor).isRegularFile();
        assertThat(quiescent).isRegularFile();
    }

    @Test
    void acceptsAnExactQuiescentContractWhenNoRoleDescriptorRemains()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        BimLwRestrictedContainerRecoveryDescriptor.completeAfterAbsence(
            fixture.lifecycle
        );
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.safe()
        );
        assertThat(daemon.requests)
            .extracting(request -> request.arguments().get(1))
            .containsExactly("ps");
    }

    @Test
    void blocksAnArmedAttemptWithoutItsPrelaunchChain() throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.delete(fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-prelaunch.v1"
        ));
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_MISSING"
            )
        );
        assertThat(daemon.requests).isEmpty();
    }

    @Test
    void reclaimsAMaterializedAttemptThatWasNeverArmed() throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.delete(fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
        ));
        Files.delete(fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        ));
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.safe()
        );
        assertThat(daemon.requests)
            .extracting(request -> request.arguments().get(1))
            .containsExactly("ps", "ps");
    }

    @Test
    void cleanupServiceDeletesAndCompletesOneNeverStartedMaterializedAttempt()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.delete(fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
        ));
        Files.delete(fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        ));
        Path input = Files.createDirectory(
            fixture.attemptRoot.resolve("input")
        );
        Files.writeString(
            input.resolve("source.ifc"),
            "ISO-10303-21;"
        );
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;
        BimLwV2LocalAttemptCleanupRecoveryPort ledger = mock(
            BimLwV2LocalAttemptCleanupRecoveryPort.class
        );
        var claim = new BimLwV2LocalAttemptCleanupRecoveryPort.ClaimedCleanup(
            501L,
            701L,
            3L,
            1L,
            fixture.markerHash
        );
        when(ledger.claimReady(5, 60L)).thenReturn(List.of(claim));
        long uid = ((Number) Files.getAttribute(
            temporaryDirectory,
            "unix:uid"
        )).longValue();
        BimLwV2LocalAttemptCleanupService service =
            new BimLwV2LocalAttemptCleanupService(
                ledger,
                temporaryDirectory,
                uid,
                fixture.recovery(daemon)
            );

        assertThat(service.reap(5, 60L)).isEqualTo(
            new BimLwV2LocalAttemptCleanupService.CleanupResult(1, 1, 0, 0)
        );
        assertThat(fixture.attemptRoot).doesNotExist();
        verify(ledger).complete(claim);
    }

    @Test
    void blocksAnExactDescriptorWrittenBeforeTheArmedFence()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.delete(fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
        ));
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_CONFLICT"
            )
        );
        assertThat(daemon.requests).isEmpty();
    }

    @Test
    void blocksAnUnarmedAttemptWhenTheExactMarkerStillHasAContainer()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.delete(fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
        ));
        Files.delete(fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        ));
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_UNARMED_CONTAINER"
            )
        );
        assertThat(daemon.requests)
            .extracting(request -> request.arguments().get(1))
            .containsExactly("ps");
    }

    @Test
    void blocksAnUnarmedAttemptWithoutExactPrelaunchEvidence()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.delete(fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
        ));
        Files.delete(fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        ));
        Files.delete(fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-prelaunch.v1"
        ));
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_PRELAUNCH_MISSING"
            )
        );
        assertThat(daemon.requests).isEmpty();
    }

    @Test
    void blocksWhenAContainerAppearsBetweenPrelaunchAbsenceQueries()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.delete(fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
        ));
        Files.delete(fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        ));
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;
        daemon.appearAfterFirstMarkerQuery = true;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_UNARMED_CONTAINER"
            )
        );
        assertThat(daemon.requests)
            .extracting(request -> request.arguments().get(1))
            .containsExactly("ps", "ps");
    }

    @Test
    void blocksContradictoryQuiescentAndActiveDescriptorWithoutDaemonAccess()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Path descriptor = fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        );
        Path quiescent = fixture.attemptRoot.resolve(
            BimLwRestrictedContainerRecoveryDescriptor.QUIESCENT_FILE_NAME
        );
        Files.write(
            quiescent,
            BimLwRestrictedContainerRecoveryDescriptor.quiescentBytes(
                fixture.lifecycle
            )
        );
        Files.setPosixFilePermissions(
            quiescent,
            PosixFilePermissions.fromString("r--------")
        );
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_STATE_CONFLICT"
            )
        );
        assertThat(daemon.requests).isEmpty();
        assertThat(descriptor).isRegularFile();
        assertThat(quiescent).isRegularFile();
    }

    @Test
    void blocksThePowerLossGapBetweenDescriptorDeletionAndQuiescence()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.delete(fixture.attemptRoot.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        ));
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_QUIESCENT_MISSING"
            )
        );
        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
    }

    @Test
    void launchingStateWithoutADaemonIsNeverSafeToDelete()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        fixture.markFenceLaunching();
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;
        AtomicInteger deletions = new AtomicInteger();

        var decision = fixture.recovery(daemon).recoverAndDelete(
            request(fixture),
            deletions::incrementAndGet
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.retry(
                "BIM_LW_CONTAINER_RECOVERY_LAUNCH_UNRESOLVED"
            )
        );
        assertThat(deletions).hasValue(0);
        assertThat(fixture.attemptRoot).exists();
        assertThat(daemon.requests)
            .extracting(request -> request.arguments().get(1))
            .containsExactly("ps");
    }

    @Test
    void invokesDeletionExactlyOnceWhileHoldingTheStableRecoveryFence()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        fixture.makeNeverArmed();
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;
        AtomicInteger deletions = new AtomicInteger();

        var decision = fixture.recovery(daemon).recoverAndDelete(
            request(fixture),
            () -> {
                deletions.incrementAndGet();
                CompletableFuture<Throwable> contender =
                    CompletableFuture.supplyAsync(() -> {
                        try (BimLwV2LocalAttemptLaunchFence.Lease ignored =
                                 fixture.launchFence.acquireForLaunch(
                                     fixture.attemptRoot,
                                     "sha256:" + fixture.markerHash
                                 )) {
                            return null;
                        } catch (Throwable failure) {
                            return failure;
                        }
                    });
                Throwable contenderFailure;
                try {
                    contenderFailure = contender.get(3, TimeUnit.SECONDS);
                } catch (Exception waitFailure) {
                    throw new IOException(
                        "launch contender did not finish",
                        waitFailure
                    );
                }
                assertThat(contenderFailure)
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("ACQUIRE_TIMEOUT");
                Files.delete(fixture.attemptRoot.resolve(
                    ".bim-lw-container-recovery-prelaunch.v1"
                ));
                Files.delete(fixture.attemptRoot.resolve(".bim-lw-cleanup"));
                Files.delete(fixture.attemptRoot);
            }
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.safe()
        );
        assertThat(deletions).hasValue(1);
        assertThat(fixture.attemptRoot).doesNotExist();
    }

    @Test
    void retriesDeletionAfterCallbackFailureAndDeletesExactlyOnce()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        fixture.makeNeverArmed();
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.present = false;
        BimLwRestrictedOrphanContainerRecovery recovery =
            fixture.recovery(daemon);
        AtomicInteger deletionAttempts = new AtomicInteger();
        AtomicInteger completedDeletions = new AtomicInteger();

        assertThatThrownBy(() ->
            recovery.recoverAndDelete(
                request(fixture),
                () -> {
                    deletionAttempts.incrementAndGet();
                    throw new IOException("simulated deletion failure");
                }
            )
        ).isInstanceOf(IOException.class)
            .hasMessageContaining("simulated deletion failure");

        assertThat(deletionAttempts).hasValue(1);
        assertThat(fixture.attemptRoot).exists();
        assertThatThrownBy(() -> fixture.launchFence.acquireForLaunch(
            fixture.attemptRoot,
            "sha256:" + fixture.markerHash
        )).isInstanceOf(IOException.class)
            .hasMessageContaining("LAUNCH_STATE_INVALID");
        try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                 fixture.launchFence.acquireForRecovery(
                     fixture.attemptRoot,
                     "sha256:" + fixture.markerHash
                 )) {
            assertThat(lease.state()).isEqualTo(
                BimLwV2LocalAttemptLaunchFence.State.DELETING
            );
        }

        var decision = recovery.recoverAndDelete(
            request(fixture),
            () -> {
                deletionAttempts.incrementAndGet();
                fixture.deleteNeverArmedRoot();
                completedDeletions.incrementAndGet();
            }
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.safe()
        );
        assertThat(deletionAttempts).hasValue(2);
        assertThat(completedDeletions).hasValue(1);
        assertThat(fixture.attemptRoot).doesNotExist();
    }

    @Test
    void retriesWhenAStillPresentMarkerCandidateCannotBeInspected()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.inspectFails = true;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.retry(
                "BIM_LW_CONTAINER_RECOVERY_INSPECT_FAILED"
            )
        );
        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
    }

    @Test
    void retriesWhenTheExactMarkerQueryIsUnavailable() throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.markerQueryFails = true;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.retry(
                "BIM_LW_CONTAINER_RECOVERY_MARKER_QUERY_FAILED"
            )
        );
        assertThat(daemon.requests).hasSize(1);
    }

    @Test
    void blocksAContainerWhoseMarkerLabelDoesNotMatchTheDescriptor()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.reportedCleanupMarkerHash = "sha256:" + "7".repeat(64);

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision.disposition()).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.Disposition.BLOCK
        );
        assertThat(daemon.requests).noneMatch(
            request -> request.arguments().contains("rm")
        );
    }

    @Test
    void blocksAnAdditionalMarkerBoundContainerBeforeInspectOrRemoval()
        throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.extraMarkerCandidate = true;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_EXTRA_CONTAINER"
            )
        );
        assertThat(daemon.requests)
            .extracting(request -> request.arguments().get(1))
            .containsExactly("ps");
    }

    @Test
    void usesOnlyTheExactCidWhenTheDaemonPersistedIt() throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        Files.writeString(
            fixture.lifecycle.cidFile(),
            ID + "\n",
            StandardCharsets.US_ASCII
        );
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.safe()
        );
        assertThat(daemon.requests.get(1).arguments().getLast()).isEqualTo(ID);
        assertThat(daemon.requests.stream()
            .filter(request -> request.arguments().contains("rm")))
            .singleElement()
            .satisfies(request -> assertThat(request.arguments()).containsExactly(
                fixture.runtimeExecutable.toString(),
                "rm",
                "--force",
                ID
            ));
    }

    @Test
    void blocksWhenTheExactMarkerStillAppearsAfterRemoval() throws Exception {
        Fixture fixture = new Fixture("ifc-evidence");
        ExactDaemon daemon = new ExactDaemon(fixture.lifecycle);
        daemon.markerVisibleAfterRemoval = true;

        var decision = recover(fixture.recovery(daemon),
            new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot,
                fixture.markerHash
            )
        );

        assertThat(decision).isEqualTo(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_MARKER_REMAINS"
            )
        );
        assertThat(daemon.requests.stream()
            .filter(request -> request.arguments().contains("rm")))
            .hasSize(1);
    }

    private static BimLwV2OrphanContainerRecoveryPort.RecoveryDecision recover(
        BimLwRestrictedOrphanContainerRecovery recovery,
        BimLwV2OrphanContainerRecoveryPort.RecoveryRequest request
    ) throws IOException {
        return recovery.recoverAndDelete(request, () -> { });
    }

    private static BimLwV2OrphanContainerRecoveryPort.RecoveryRequest request(
        Fixture fixture
    ) {
        return new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
            fixture.attemptRoot,
            fixture.markerHash
        );
    }

    private final class Fixture {
        private final Path attemptRoot;
        private final Path runtimeExecutable = Path.of("/audited/podman");
        private final String markerHash;
        private final BimFragmentsProbeHostRuntimeIdentity hostIdentity;
        private final BimLwRestrictedContainerLifecycle lifecycle;
        private final BimLwV2LocalAttemptLaunchFence launchFence;
        private boolean fencePrepared;

        private Fixture(String role) throws Exception {
            attemptRoot = Files.createDirectory(
                temporaryDirectory.resolve("attempt-501-701")
            ).toRealPath();
            Files.setPosixFilePermissions(
                attemptRoot,
                PosixFilePermissions.fromString("rwx------")
            );
            Path marker = attemptRoot.resolve(".bim-lw-cleanup");
            Files.writeString(
                marker,
                HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                        attemptRoot.toString().getBytes(StandardCharsets.UTF_8)
                    )
                )
            );
            Files.setPosixFilePermissions(
                marker,
                PosixFilePermissions.fromString("r--------")
            );
            markerHash = BimLwRestrictedContainerLifecycle
                .readCleanupMarkerHash(attemptRoot)
                .substring("sha256:".length());
            Path prelaunch = attemptRoot.resolve(
                ".bim-lw-container-recovery-prelaunch.v1"
            );
            Files.writeString(
                prelaunch,
                "bim-lw-container-recovery-prelaunch-v1\n"
                    + "cleanup-marker-hash=sha256:" + markerHash + "\n"
            );
            Files.setPosixFilePermissions(
                prelaunch,
                PosixFilePermissions.fromString("r--------")
            );
            Path home = Files.createDirectory(
                temporaryDirectory.resolve("home")
            );
            Path runtime = Files.createDirectory(
                temporaryDirectory.resolve("runtime")
            );
            long uid = ((Number) Files.getAttribute(
                attemptRoot,
                "unix:uid"
            )).longValue();
            long gid = ((Number) Files.getAttribute(
                attemptRoot,
                "unix:gid"
            )).longValue();
            hostIdentity = new BimFragmentsProbeHostRuntimeIdentity(
                uid,
                gid,
                home,
                runtime
            );
            launchFence = new BimLwV2LocalAttemptLaunchFence(
                uid,
                Duration.ofSeconds(1)
            );
            launchFence.initialize(
                attemptRoot,
                "sha256:" + markerHash
            );
            lifecycle = BimLwRestrictedContainerLifecycle.create(
                runtimeExecutable,
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                attemptRoot,
                role,
                "converter-v1",
                new BimLwV2ContainerExecutionScope(
                    "execution-1",
                    "sha256:" + "e".repeat(64)
                ),
                new BimLwRestrictedWorkerIdentity(
                    "registry.invalid/worker@sha256:" + "a".repeat(64),
                    "sha256:" + "a".repeat(64),
                    role.equals("ifc-evidence")
                        ? "git-" + "b".repeat(40)
                        : "sha256:" + "a".repeat(64)
                )
            );
            BimLwRestrictedContainerRecoveryDescriptor.persistBeforeLaunch(
                lifecycle
            );
        }

        private BimLwRestrictedOrphanContainerRecovery recovery(
            ExactDaemon daemon
        ) {
            prepareFenceState();
            return new BimLwRestrictedOrphanContainerRecovery(
                daemon,
                runtimeExecutable,
                BimLwContainerRuntimeKind.PODMAN_ROOTLESS,
                hostIdentity,
                Duration.ofSeconds(1)
            );
        }

        private void makeNeverArmed() throws IOException {
            Files.delete(attemptRoot.resolve(
                BimLwRestrictedContainerRecoveryDescriptor.ARMED_FILE_NAME
            ));
            Files.delete(attemptRoot.resolve(
                ".bim-lw-container-recovery-ifc-evidence.v1"
            ));
        }

        private void deleteNeverArmedRoot() throws IOException {
            Files.delete(attemptRoot.resolve(
                ".bim-lw-container-recovery-prelaunch.v1"
            ));
            Files.delete(attemptRoot.resolve(".bim-lw-cleanup"));
            Files.delete(attemptRoot);
        }

        private void markFenceLaunching() throws IOException {
            try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                     launchFence.acquireForLaunch(
                         attemptRoot,
                         "sha256:" + markerHash
                     )) {
                lease.markLaunching();
            }
            fencePrepared = true;
        }

        private void prepareFenceState() {
            if (fencePrepared || !Files.exists(attemptRoot)) return;
            try {
                Path armed = attemptRoot.resolve(
                    BimLwRestrictedContainerRecoveryDescriptor
                        .ARMED_FILE_NAME
                );
                if (!Files.exists(armed)) return;
                try (BimLwV2LocalAttemptLaunchFence.Lease lease =
                    launchFence.acquireForLaunch(
                        attemptRoot,
                        "sha256:" + markerHash
                    )) {
                    if (Files.exists(attemptRoot.resolve(
                        BimLwRestrictedContainerRecoveryDescriptor
                            .QUIESCENT_FILE_NAME
                    ))) {
                        lease.markQuiescent();
                    } else {
                        lease.markLaunching();
                        lease.markVisible();
                    }
                }
                fencePrepared = true;
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        }
    }

    private static final class ExactDaemon
        implements BimLwRestrictedContainerProcessRunner.ProcessFactory {

        private final BimLwRestrictedContainerLifecycle lifecycle;
        private final CopyOnWriteArrayList<
            BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest
        > requests = new CopyOnWriteArrayList<>();
        private boolean present = true;
        private boolean inspectFails;
        private boolean markerQueryFails;
        private boolean extraMarkerCandidate;
        private boolean markerVisibleAfterRemoval;
        private boolean appearAfterFirstMarkerQuery;
        private int markerQueries;
        private String reportedCleanupMarkerHash;

        private ExactDaemon(BimLwRestrictedContainerLifecycle lifecycle) {
            this.lifecycle = lifecycle;
        }

        @Override
        public BimLwRestrictedContainerProcessRunner.ManagedProcess start(
            BimLwRestrictedContainerProcessRunner.ProcessLaunchRequest request
        ) {
            requests.add(request);
            List<String> arguments = request.arguments();
            return switch (arguments.get(1)) {
                case "inspect" -> process(
                    inspectFails ? 125 : present ? 0 : 1,
                    inspectFails || !present ? "" : inspectOutput()
                );
                case "rm" -> {
                    present = false;
                    yield process(0, "");
                }
                case "ps" -> list(arguments);
                default -> throw new AssertionError(arguments);
            };
        }

        private BimLwRestrictedContainerProcessRunner.ManagedProcess list(
            List<String> arguments
        ) {
            String filter = arguments.stream()
                .filter(argument -> argument.startsWith("--filter="))
                .map(argument -> argument.substring("--filter=".length()))
                .findFirst()
                .orElseThrow();
            boolean markerQuery = filter.startsWith("label=");
            if (markerQuery && markerQueryFails) return process(125, "");
            if (markerQuery) markerQueries++;
            StringBuilder output = new StringBuilder();
            if (
                present
                    || (markerQuery && markerVisibleAfterRemoval)
                    || (markerQuery
                        && appearAfterFirstMarkerQuery
                        && markerQueries >= 2)
            ) {
                output.append(ID)
                    .append('\t')
                    .append(lifecycle.containerName())
                    .append('\n');
            }
            if (markerQuery && extraMarkerCandidate) {
                output.append("2".repeat(64))
                    .append('\t')
                    .append("foreign-exact-name")
                    .append('\n');
            }
            return process(0, output.toString());
        }

        private String inspectOutput() {
            return String.join(
                "\t",
                ID,
                "/" + lifecycle.containerName(),
                lifecycle.expectedImageReference(),
                lifecycle.executionHash(),
                lifecycle.launchNonce(),
                lifecycle.role(),
                lifecycle.purpose(),
                lifecycle.sourceBindingDigest(),
                reportedCleanupMarkerHash == null
                    ? lifecycle.cleanupMarkerHash()
                    : reportedCleanupMarkerHash,
                lifecycle.expectedImageDigest()
            ) + "\n";
        }
    }

    private static BimLwRestrictedContainerProcessRunner.ManagedProcess process(
        int exitCode,
        String stdout
    ) {
        return new BimLwRestrictedContainerProcessRunner.ManagedProcess() {
            @Override
            public InputStream stdout() {
                return new ByteArrayInputStream(
                    stdout.getBytes(StandardCharsets.UTF_8)
                );
            }

            @Override
            public InputStream stderr() {
                return new ByteArrayInputStream(new byte[0]);
            }

            @Override
            public CompletableFuture<Integer> exitCode() {
                return CompletableFuture.completedFuture(exitCode);
            }

            @Override
            public void closeStdin() {}

            @Override
            public void killTree() {}
        };
    }
}
