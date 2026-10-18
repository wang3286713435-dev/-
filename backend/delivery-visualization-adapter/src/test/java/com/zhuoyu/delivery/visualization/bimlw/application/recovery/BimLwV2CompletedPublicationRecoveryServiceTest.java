package com.zhuoyu.delivery.visualization.bimlw.application.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2OperationIdentityFactory;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BimLwV2CompletedPublicationRecoveryServiceTest {

    private static final String FENCE = "f".repeat(64);
    private static final UUID EVENT = UUID.fromString(
        "01234567-89ab-8def-8123-456789abcdef"
    );

    @Test
    void reconcilesCompletedEightPlusOneBeforePromotingAndPublishingReady() {
        Fixture fixture = new Fixture();
        fixture.reconciledState(ArtifactStorePort.V2BatchState.COMPLETED);

        var result = fixture.service.recover(fixture.command());

        assertThat(result.status())
            .isEqualTo(BimLwV2CompletedPublicationRecoveryService.Status.READY);
        assertThat(result.batchState())
            .isEqualTo(ArtifactStorePort.V2BatchState.COMPLETED);
        assertThat(result.readyPublication()).isSameAs(fixture.ready);
        var order = inOrder(
            fixture.recoveryRepository,
            fixture.artifactStore,
            fixture.identityFactory,
            fixture.publicationRepository
        );
        order.verify(fixture.recoveryRepository).claimOutcomeUnknown(any());
        order.verify(fixture.artifactStore).reconcileV2(fixture.batchCommand);
        order.verify(fixture.recoveryRepository).promoteCompletedBatch(any());
        order.verify(fixture.identityFactory).deriveReadyEventId(
            fixture.batchHandle,
            fixture.attemptHandle,
            fixture.idempotencyKey
        );
        order.verify(fixture.publicationRepository).publishVisualReady(any());
    }

    @Test
    void leavesStagedOrCleanedEvidenceOutcomeUnknownAndNeverPublishes() {
        for (ArtifactStorePort.V2BatchState state : new ArtifactStorePort.V2BatchState[] {
            ArtifactStorePort.V2BatchState.STAGED,
            ArtifactStorePort.V2BatchState.CLEANED,
            ArtifactStorePort.V2BatchState.OUTCOME_UNKNOWN
        }) {
            Fixture fixture = new Fixture();
            fixture.reconciledState(state);

            var result = fixture.service.recover(fixture.command());

            assertThat(result.status()).isEqualTo(
                BimLwV2CompletedPublicationRecoveryService.Status.DEFERRED
            );
            assertThat(result.batchState()).isEqualTo(state);
            verify(fixture.recoveryRepository, never())
                .promoteCompletedBatch(any());
            verify(fixture.publicationRepository, never())
                .publishVisualReady(any());
        }
    }

    @Test
    void rejectsCompletedResultForAnotherBatchOrAttempt() {
        Fixture fixture = new Fixture();
        var mismatched = mock(ArtifactStorePort.V2ArtifactBatch.class);
        when(mismatched.batchHandle()).thenReturn(
            new ArtifactStorePort.V2BatchHandle(
                "bimbatch_" + "9".repeat(64)
            )
        );
        when(mismatched.attemptHandle()).thenReturn(fixture.attemptHandle);
        var mismatchedResult = new ArtifactStorePort.V2BatchResult(
            new ArtifactStorePort.V2BatchHandle(
                "bimbatch_" + "9".repeat(64)
            ),
            fixture.attemptHandle,
            ArtifactStorePort.V2BatchState.COMPLETED,
            false,
            mismatched
        );
        when(fixture.artifactStore.reconcileV2(fixture.batchCommand))
            .thenReturn(mismatchedResult);

        assertThatThrownBy(() -> fixture.service.recover(fixture.command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("identity");
        verify(fixture.recoveryRepository, never()).promoteCompletedBatch(any());
    }

    @Test
    void marksOutcomeUnknownAgainWhenFinalReadyTransactionFails() {
        Fixture fixture = new Fixture();
        fixture.reconciledState(ArtifactStorePort.V2BatchState.COMPLETED);
        RuntimeException failure = new RuntimeException("database unavailable");
        when(fixture.publicationRepository.publishVisualReady(any()))
            .thenThrow(failure);

        assertThatThrownBy(() -> fixture.service.recover(fixture.command()))
            .isSameAs(failure);

        var unknown = ArgumentCaptor.forClass(
            BimLwV2AttemptLifecycleRepository.MarkOutcomeUnknownCommand.class
        );
        verify(fixture.lifecycleRepository).markOutcomeUnknown(unknown.capture());
        assertThat(unknown.getValue().claim()).isEqualTo(fixture.recovery.claim());
    }

    private static final class Fixture {

        private final BimLwV2PublicationRecoveryRepository recoveryRepository =
            mock(BimLwV2PublicationRecoveryRepository.class);
        private final ArtifactStorePort artifactStore = mock(ArtifactStorePort.class);
        private final BimLwV2OperationIdentityFactory identityFactory =
            mock(BimLwV2OperationIdentityFactory.class);
        private final BimLwV2PublicationRepository publicationRepository =
            mock(BimLwV2PublicationRepository.class);
        private final BimLwV2AttemptLifecycleRepository lifecycleRepository =
            mock(BimLwV2AttemptLifecycleRepository.class);
        private final ArtifactStorePort.V2BatchHandle batchHandle =
            new ArtifactStorePort.V2BatchHandle(
                "bimbatch_" + "1".repeat(64)
            );
        private final ArtifactStorePort.V2AttemptHandle attemptHandle =
            new ArtifactStorePort.V2AttemptHandle(
                "bimattempt_" + "2".repeat(64)
            );
        private final ArtifactStorePort.V2IdempotencyKey idempotencyKey =
            new ArtifactStorePort.V2IdempotencyKey(
                "bimcmd_" + "3".repeat(64)
            );
        private final ArtifactStorePort.V2BatchCommand batchCommand =
            new ArtifactStorePort.V2BatchCommand(
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
        private final BimLwV2AttemptClaim claim = new BimLwV2AttemptClaim(
            81L,
            71L,
            8L,
            FENCE
        );
        private final BimLwV2PublicationRecoveryRepository.RecoveryLease recovery =
            new BimLwV2PublicationRecoveryRepository.RecoveryLease(
                claim,
                "recovery-a",
                91L,
                batchCommand
            );
        private final BimLwV2PublicationRepository.PublicationResult ready =
            new BimLwV2PublicationRepository.PublicationResult(
                101L,
                91L,
                null,
                1L
            );
        private final BimLwV2CompletedPublicationRecoveryService service;

        private Fixture() {
            when(recoveryRepository.claimOutcomeUnknown(any()))
                .thenReturn(recovery);
            when(recoveryRepository.promoteCompletedBatch(any()))
                .thenReturn(claim);
            when(identityFactory.deriveReadyEventId(
                batchHandle,
                attemptHandle,
                idempotencyKey
            )).thenReturn(EVENT);
            when(publicationRepository.publishVisualReady(any()))
                .thenReturn(ready);
            service = new BimLwV2CompletedPublicationRecoveryService(
                recoveryRepository,
                artifactStore,
                identityFactory,
                publicationRepository,
                lifecycleRepository,
                () -> FENCE
            );
        }

        private void reconciledState(ArtifactStorePort.V2BatchState state) {
            ArtifactStorePort.V2ArtifactBatch batch = null;
            if (state == ArtifactStorePort.V2BatchState.STAGED
                || state == ArtifactStorePort.V2BatchState.COMPLETED) {
                batch = mock(ArtifactStorePort.V2ArtifactBatch.class);
                when(batch.batchHandle()).thenReturn(batchHandle);
                when(batch.attemptHandle()).thenReturn(attemptHandle);
            }
            var result = new ArtifactStorePort.V2BatchResult(
                batchHandle,
                attemptHandle,
                state,
                false,
                batch
            );
            when(artifactStore.reconcileV2(batchCommand)).thenReturn(result);
        }

        private BimLwV2CompletedPublicationRecoveryService.Command command() {
            return new BimLwV2CompletedPublicationRecoveryService.Command(
                71L,
                81L,
                "recovery-a",
                300L
            );
        }
    }
}
