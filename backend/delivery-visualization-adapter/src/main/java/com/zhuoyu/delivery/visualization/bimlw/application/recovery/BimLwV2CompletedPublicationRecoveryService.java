package com.zhuoyu.delivery.visualization.bimlw.application.recovery;

import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2OperationIdentityFactory;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.util.Objects;
import java.util.UUID;

/**
 * Recovers an interrupted publication without rerunning the converter or
 * republishing an object batch whose outcome is not authoritative.
 */
public final class BimLwV2CompletedPublicationRecoveryService {

    private final BimLwV2PublicationRecoveryRepository recoveryRepository;
    private final ArtifactStorePort artifactStore;
    private final BimLwV2OperationIdentityFactory identityFactory;
    private final BimLwV2PublicationRepository publicationRepository;
    private final BimLwV2AttemptLifecycleRepository lifecycleRepository;
    private final FencingTokenGenerator fencingTokens;

    public BimLwV2CompletedPublicationRecoveryService(
        BimLwV2PublicationRecoveryRepository recoveryRepository,
        ArtifactStorePort artifactStore,
        BimLwV2OperationIdentityFactory identityFactory,
        BimLwV2PublicationRepository publicationRepository,
        BimLwV2AttemptLifecycleRepository lifecycleRepository,
        FencingTokenGenerator fencingTokens
    ) {
        this.recoveryRepository = Objects.requireNonNull(
            recoveryRepository,
            "recoveryRepository"
        );
        this.artifactStore = Objects.requireNonNull(
            artifactStore,
            "artifactStore"
        );
        this.identityFactory = Objects.requireNonNull(
            identityFactory,
            "identityFactory"
        );
        this.publicationRepository = Objects.requireNonNull(
            publicationRepository,
            "publicationRepository"
        );
        this.lifecycleRepository = Objects.requireNonNull(
            lifecycleRepository,
            "lifecycleRepository"
        );
        this.fencingTokens = Objects.requireNonNull(
            fencingTokens,
            "fencingTokens"
        );
    }

    public RecoveryResult recover(Command command) {
        Command safe = Objects.requireNonNull(command, "command");
        var recovery = recoveryRepository.claimOutcomeUnknown(
            new BimLwV2PublicationRecoveryRepository.ClaimRecoveryCommand(
                safe.jobId(),
                safe.attemptId(),
                safe.leaseOwner(),
                Objects.requireNonNull(
                    fencingTokens.nextFencingToken(),
                    "recovery fencing token"
                ),
                safe.leaseSeconds()
            )
        );
        ArtifactStorePort.V2BatchCommand batch = recovery.batchCommand();
        ArtifactStorePort.V2BatchResult reconciled = Objects.requireNonNull(
            artifactStore.reconcileV2(batch),
            "reconciled batch result"
        );
        verifyResultIdentity(batch, reconciled);
        if (reconciled.state() != ArtifactStorePort.V2BatchState.COMPLETED) {
            return new RecoveryResult(
                Status.DEFERRED,
                reconciled.state(),
                null
            );
        }
        if (reconciled.artifactBatch() == null) {
            throw new IllegalStateException(
                "BIM-LW completed recovery lacks exact 8+1 evidence"
            );
        }

        var claim = recoveryRepository.promoteCompletedBatch(
            new BimLwV2PublicationRecoveryRepository.PromoteCompletedCommand(
                recovery
            )
        );
        try {
            UUID eventId = identityFactory.deriveReadyEventId(
                batch.batchHandle(),
                batch.attemptHandle(),
                batch.idempotencyKey()
            );
            BimLwV2PublicationRepository.PublicationResult ready =
                Objects.requireNonNull(
                    publicationRepository.publishVisualReady(
                        new BimLwV2PublicationRepository.PublishReadyCommand(
                            recovery.artifactSetId(),
                            claim.attemptId(),
                            claim.leaseEpoch(),
                            claim.fencingToken(),
                            eventId.toString(),
                            batch.idempotencyKey().value()
                        )
                    ),
                    "READY publication"
                );
            return new RecoveryResult(
                Status.READY,
                reconciled.state(),
                ready
            );
        } catch (RuntimeException primary) {
            try {
                lifecycleRepository.markOutcomeUnknown(
                    new BimLwV2AttemptLifecycleRepository
                        .MarkOutcomeUnknownCommand(claim)
                );
            } catch (RuntimeException transitionFailure) {
                primary.addSuppressed(transitionFailure);
            }
            throw primary;
        }
    }

    private static void verifyResultIdentity(
        ArtifactStorePort.V2BatchCommand expected,
        ArtifactStorePort.V2BatchResult actual
    ) {
        boolean exact = expected.batchHandle().equals(actual.batchHandle())
            && expected.attemptHandle().equals(actual.attemptHandle());
        ArtifactStorePort.V2ArtifactBatch artifactBatch =
            actual.artifactBatch();
        if (artifactBatch != null) {
            exact = exact
                && expected.batchHandle().equals(
                    artifactBatch.batchHandle()
                )
                && expected.attemptHandle().equals(
                    artifactBatch.attemptHandle()
                );
        }
        if (!exact) {
            throw new IllegalStateException(
                "BIM-LW reconciled batch identity does not match recovery"
            );
        }
    }

    @FunctionalInterface
    public interface FencingTokenGenerator {
        String nextFencingToken();
    }

    public enum Status {
        READY,
        DEFERRED
    }

    public record Command(
        long jobId,
        long attemptId,
        String leaseOwner,
        long leaseSeconds
    ) {}

    public record RecoveryResult(
        Status status,
        ArtifactStorePort.V2BatchState batchState,
        BimLwV2PublicationRepository.PublicationResult readyPublication
    ) {}
}
