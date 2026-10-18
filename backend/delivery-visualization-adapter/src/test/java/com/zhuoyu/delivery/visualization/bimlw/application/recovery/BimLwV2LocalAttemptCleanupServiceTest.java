package com.zhuoyu.delivery.visualization.bimlw.application.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

class BimLwV2LocalAttemptCleanupServiceTest {

    private static final String NONCE = "a".repeat(64);

    @TempDir
    Path temporaryDirectory;

    @Test
    void deletesOnlyTheExactPrivateMarkedAttemptAndCompletesTheClaim()
        throws Exception {
        Fixture fixture = new Fixture();
        Path root = fixture.validAttemptRoot();
        Files.writeString(
            Files.createDirectory(root.resolve("output")).resolve("part.bin"),
            "candidate",
            StandardCharsets.US_ASCII
        );

        BimLwV2LocalAttemptCleanupService.CleanupResult result =
            fixture.service.reap(5, 60L);

        assertThat(result).isEqualTo(
            new BimLwV2LocalAttemptCleanupService.CleanupResult(1, 1, 0, 0)
        );
        assertThat(root).doesNotExist();
        verify(fixture.recovery).complete(fixture.claim);
    }

    @Test
    void missingRootIsAnIdempotentSuccessfulCleanup() throws Exception {
        Fixture fixture = new Fixture();

        assertThat(fixture.service.reap(5, 60L).completed()).isEqualTo(1);

        verify(fixture.recovery).complete(fixture.claim);
        verify(fixture.containerRecovery).recoverAndDelete(
            eq(new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot(),
                fixture.claim.markerNonceHash()
            )),
            any()
        );
    }

    @Test
    void staleLeaseMarkerNeverDeletesANewerAttemptRoot() throws Exception {
        Fixture fixture = new Fixture();
        Path root = fixture.validAttemptRoot("b".repeat(64));

        assertThat(fixture.service.reap(5, 60L).blocked()).isEqualTo(1);

        assertThat(root).exists();
        verify(fixture.recovery).block(
            fixture.claim,
            "BIM_LW_LOCAL_CLEANUP_MARKER_MISMATCH"
        );
        verify(fixture.recovery).claimReady(5, 60L);
        verifyNoMoreInteractions(fixture.recovery);
    }

    @Test
    void symlinkAttemptRootFailsClosedWithoutTouchingItsTarget()
        throws Exception {
        Fixture fixture = new Fixture();
        Path foreign = Files.createDirectory(temporaryDirectory.resolve("foreign"));
        Files.writeString(foreign.resolve("keep.txt"), "keep");
        Files.createSymbolicLink(fixture.attemptRoot(), foreign);

        assertThat(fixture.service.reap(5, 60L).blocked()).isEqualTo(1);

        assertThat(foreign.resolve("keep.txt")).exists();
        verify(fixture.recovery).block(
            fixture.claim,
            "BIM_LW_LOCAL_CLEANUP_ROOT_INVALID"
        );
    }

    @Test
    void hardLinkedMarkerFailsClosed() throws Exception {
        Fixture fixture = new Fixture();
        Path root = fixture.validAttemptRoot();
        Files.createLink(root.resolve("marker-copy"), fixture.marker(root));

        assertThat(fixture.service.reap(5, 60L).blocked()).isEqualTo(1);

        assertThat(root).exists();
        verify(fixture.recovery).block(
            fixture.claim,
            "BIM_LW_LOCAL_CLEANUP_MARKER_INVALID"
        );
    }

    @Test
    void databaseCompletionFailureLeavesDeletedRootSafeForIdempotentRetry()
        throws Exception {
        Fixture fixture = new Fixture();
        Path root = fixture.validAttemptRoot();
        when(fixture.recovery.claimReady(5, 60L))
            .thenReturn(List.of(fixture.claim), List.of(fixture.claim));
        doThrow(new IllegalStateException("database unavailable"))
            .doNothing()
            .when(fixture.recovery)
            .complete(fixture.claim);

        assertThatThrownBy(() -> fixture.service.reap(5, 60L))
            .isInstanceOf(IllegalStateException.class);
        assertThat(root).doesNotExist();

        assertThat(fixture.service.reap(5, 60L).completed()).isEqualTo(1);
        InOrder order = inOrder(fixture.recovery);
        order.verify(fixture.recovery).claimReady(5, 60L);
        order.verify(fixture.recovery).complete(fixture.claim);
        order.verify(fixture.recovery).claimReady(5, 60L);
            order.verify(fixture.recovery).complete(fixture.claim);
    }

    @Test
    void retainsTheRootAndRetriesWhenDaemonRecoveryIsUnavailable()
        throws Exception {
        Fixture fixture = new Fixture();
        Path root = fixture.validAttemptRoot();
        when(fixture.containerRecovery.recoverAndDelete(
            eq(new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot(),
                fixture.claim.markerNonceHash()
            )),
            any()
        )).thenReturn(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.retry(
                "BIM_LW_CONTAINER_RECOVERY_CONTROL_FAILED"
            )
        );

        assertThat(fixture.service.reap(5, 60L)).isEqualTo(
            new BimLwV2LocalAttemptCleanupService.CleanupResult(1, 0, 1, 0)
        );
        assertThat(root).exists();
        verify(fixture.recovery).retry(
            fixture.claim,
            "BIM_LW_CONTAINER_RECOVERY_CONTROL_FAILED"
        );
    }

    @Test
    void retainsTheRootAndBlocksOnAmbiguousContainerIdentity()
        throws Exception {
        Fixture fixture = new Fixture();
        Path root = fixture.validAttemptRoot();
        when(fixture.containerRecovery.recoverAndDelete(
            eq(new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot(),
                fixture.claim.markerNonceHash()
            )),
            any()
        )).thenReturn(
            BimLwV2OrphanContainerRecoveryPort.RecoveryDecision.block(
                "BIM_LW_CONTAINER_RECOVERY_IDENTITY_MISMATCH"
            )
        );

        assertThat(fixture.service.reap(5, 60L)).isEqualTo(
            new BimLwV2LocalAttemptCleanupService.CleanupResult(1, 0, 0, 1)
        );
        assertThat(root).exists();
        verify(fixture.recovery).block(
            fixture.claim,
            "BIM_LW_CONTAINER_RECOVERY_IDENTITY_MISMATCH"
        );
    }

    @Test
    void refusesDeletionWhenTheAttemptRootFileKeyDriftsUnderRecovery()
        throws Exception {
        Fixture fixture = new Fixture();
        Path originalRoot = fixture.validAttemptRoot();
        Path displacedRoot = fixture.attemptsRoot.resolve(
            "displaced-attempt-501-701"
        );
        when(fixture.containerRecovery.recoverAndDelete(
            eq(new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot(),
                fixture.claim.markerNonceHash()
            )),
            any()
        )).thenAnswer(invocation -> {
            Files.move(originalRoot, displacedRoot);
            fixture.validAttemptRoot();
            invocation
                .<BimLwV2OrphanContainerRecoveryPort.SafeDeletion>
                    getArgument(1)
                .delete();
            return BimLwV2OrphanContainerRecoveryPort
                .RecoveryDecision.safe();
        });

        assertThat(fixture.service.reap(5, 60L)).isEqualTo(
            new BimLwV2LocalAttemptCleanupService.CleanupResult(1, 0, 1, 0)
        );

        assertThat(fixture.attemptRoot()).exists();
        assertThat(displacedRoot).exists();
        verify(fixture.recovery).retry(
            fixture.claim,
            "BIM_LW_LOCAL_CLEANUP_IO_FAILED"
        );
        verify(fixture.recovery, never()).complete(fixture.claim);
    }

    @Test
    void refusesDeletionWhenTheCleanupMarkerFileKeyDriftsUnderRecovery()
        throws Exception {
        Fixture fixture = new Fixture();
        Path root = fixture.validAttemptRoot();
        Path marker = fixture.marker(root);
        Path displacedMarker = root.resolve(".bim-lw-cleanup.displaced");
        when(fixture.containerRecovery.recoverAndDelete(
            eq(new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                fixture.attemptRoot(),
                fixture.claim.markerNonceHash()
            )),
            any()
        )).thenAnswer(invocation -> {
            Files.move(marker, displacedMarker);
            Files.writeString(
                marker,
                NONCE,
                StandardCharsets.US_ASCII
            );
            Files.setPosixFilePermissions(
                marker,
                Set.of(PosixFilePermission.OWNER_READ)
            );
            invocation
                .<BimLwV2OrphanContainerRecoveryPort.SafeDeletion>
                    getArgument(1)
                .delete();
            return BimLwV2OrphanContainerRecoveryPort
                .RecoveryDecision.safe();
        });

        assertThat(fixture.service.reap(5, 60L)).isEqualTo(
            new BimLwV2LocalAttemptCleanupService.CleanupResult(1, 0, 1, 0)
        );

        assertThat(root).exists();
        assertThat(marker).exists();
        assertThat(displacedMarker).exists();
        verify(fixture.recovery).retry(
            fixture.claim,
            "BIM_LW_LOCAL_CLEANUP_IO_FAILED"
        );
        verify(fixture.recovery, never()).complete(fixture.claim);
    }

    @Test
    void retriesDeletionFromTheSameQuarantinedRootAfterAPartialFailure()
        throws Exception {
        Fixture fixture = new Fixture();
        Path root = fixture.validAttemptRoot();
        Path blockedDirectory = Files.createDirectory(root.resolve("blocked"));
        Files.writeString(blockedDirectory.resolve("keep.bin"), "keep");
        Files.setPosixFilePermissions(
            blockedDirectory,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_EXECUTE
            )
        );

        assertThat(fixture.service.reap(5, 60L).retried()).isEqualTo(1);

        Path quarantine = fixture.attemptsRoot.resolve(
            ".bim-lw-delete-attempt-501-701-" + fixture.claim.markerNonceHash()
        );
        assertThat(root).doesNotExist();
        assertThat(quarantine).isDirectory();
        Files.setPosixFilePermissions(
            quarantine.resolve("blocked"),
            directoryPermissions()
        );

        assertThat(fixture.service.reap(5, 60L).completed()).isEqualTo(1);

        assertThat(quarantine).doesNotExist();
        verify(fixture.recovery).complete(fixture.claim);
    }

    @Test
    void legacyConstructorIsFailClosedEvenWhenTheRootIsAlreadyMissing()
        throws Exception {
        Fixture fixture = new Fixture();
        BimLwV2LocalAttemptCleanupService legacy =
            new BimLwV2LocalAttemptCleanupService(
                fixture.recovery,
                fixture.attemptsRoot,
                fixture.uid
            );

        assertThat(legacy.reap(5, 60L)).isEqualTo(
            new BimLwV2LocalAttemptCleanupService.CleanupResult(1, 0, 1, 0)
        );
        verify(fixture.recovery).retry(
            fixture.claim,
            "BIM_LW_CONTAINER_RECOVERY_UNWIRED"
        );
    }

    private final class Fixture {
        private final BimLwV2LocalAttemptCleanupRecoveryPort recovery =
            mock(BimLwV2LocalAttemptCleanupRecoveryPort.class);
        private final BimLwV2OrphanContainerRecoveryPort containerRecovery =
            mock(BimLwV2OrphanContainerRecoveryPort.class);
        private final long uid;
        private final Path attemptsRoot;
        private final BimLwV2LocalAttemptCleanupRecoveryPort.ClaimedCleanup claim;
        private final BimLwV2LocalAttemptCleanupService service;

        private Fixture() throws Exception {
            attemptsRoot = Files.createDirectory(
                temporaryDirectory.resolve("attempts")
            );
            Files.setPosixFilePermissions(attemptsRoot, directoryPermissions());
            uid = ((Number) Files.getAttribute(
                attemptsRoot,
                "unix:uid",
                LinkOption.NOFOLLOW_LINKS
            )).longValue();
            claim = new BimLwV2LocalAttemptCleanupRecoveryPort.ClaimedCleanup(
                501L,
                701L,
                3L,
                1L,
                sha256(NONCE)
            );
            when(recovery.claimReady(5, 60L)).thenReturn(List.of(claim));
            when(containerRecovery.recoverAndDelete(
                eq(new BimLwV2OrphanContainerRecoveryPort.RecoveryRequest(
                    attemptRoot(),
                    claim.markerNonceHash()
                )),
                any()
            )).thenAnswer(invocation -> {
                invocation
                    .<BimLwV2OrphanContainerRecoveryPort.SafeDeletion>
                        getArgument(1)
                    .delete();
                return BimLwV2OrphanContainerRecoveryPort
                    .RecoveryDecision.safe();
            });
            service = new BimLwV2LocalAttemptCleanupService(
                recovery,
                attemptsRoot,
                uid,
                containerRecovery
            );
        }

        private Path attemptRoot() {
            return attemptsRoot.resolve("attempt-501-701");
        }

        private Path validAttemptRoot() throws Exception {
            return validAttemptRoot(NONCE);
        }

        private Path validAttemptRoot(String nonce) throws Exception {
            Path root = Files.createDirectory(attemptRoot());
            Files.setPosixFilePermissions(root, directoryPermissions());
            Path marker = marker(root);
            Files.writeString(marker, nonce, StandardCharsets.US_ASCII);
            Files.setPosixFilePermissions(
                marker,
                Set.of(PosixFilePermission.OWNER_READ)
            );
            return root;
        }

        private Path marker(Path root) {
            return root.resolve(".bim-lw-cleanup");
        }
    }

    private static Set<PosixFilePermission> directoryPermissions() {
        return Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
        );
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(
                value.getBytes(StandardCharsets.US_ASCII)
            )
        );
    }
}
