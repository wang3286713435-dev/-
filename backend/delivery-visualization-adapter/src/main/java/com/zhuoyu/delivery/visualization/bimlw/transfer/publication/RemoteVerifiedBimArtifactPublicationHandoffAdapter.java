package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2CandidatePublicationPort;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2CandidatePublicationOrchestrator;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2PublicationException;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactValidationException;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactPublicationHandoffPort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Safely bridges one remote, server-verified 8+1 package into the existing
 * fenced BIM-LW READY publication chain.
 */
public final class RemoteVerifiedBimArtifactPublicationHandoffAdapter
    implements BimWorkerArtifactPublicationHandoffPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(
        RemoteVerifiedBimArtifactPublicationHandoffAdapter.class
    );

    private static final String ACCEPTED = "REMOTE_CANDIDATE_ACCEPTED";
    private static final String REJECTED = "REMOTE_CANDIDATE_REJECTED";
    private static final String OUTCOME_UNKNOWN =
        "REMOTE_CANDIDATE_OUTCOME_UNKNOWN";

    private final BimWorkerPublicationDecisionStorePort decisionStore;
    private final RemoteVerifiedBimArtifactMaterializer materializer;
    private final BimWorkerPublicationOwnershipProbeFactory ownershipFactory;
    private final BimWorkerPublicationFragmentsProbeFactory fragmentsFactory;
    private final CandidatePublisher publisher;
    private final Clock clock;
    private final String publisherHandle;
    private final Duration reservationTtl;

    public RemoteVerifiedBimArtifactPublicationHandoffAdapter(
        BimWorkerPublicationDecisionStorePort decisionStore,
        RemoteVerifiedBimArtifactMaterializer materializer,
        BimWorkerPublicationOwnershipProbeFactory ownershipFactory,
        BimWorkerPublicationFragmentsProbeFactory fragmentsFactory,
        BimLwV2CandidatePublicationOrchestrator orchestrator,
        Clock clock,
        String publisherHandle,
        Duration reservationTtl
    ) {
        this(
            decisionStore,
            materializer,
            ownershipFactory,
            fragmentsFactory,
            orchestratorPublisher(orchestrator),
            clock,
            publisherHandle,
            reservationTtl
        );
    }

    RemoteVerifiedBimArtifactPublicationHandoffAdapter(
        BimWorkerPublicationDecisionStorePort decisionStore,
        RemoteVerifiedBimArtifactMaterializer materializer,
        BimWorkerPublicationOwnershipProbeFactory ownershipFactory,
        BimWorkerPublicationFragmentsProbeFactory fragmentsFactory,
        CandidatePublisher publisher,
        Clock clock,
        String publisherHandle,
        Duration reservationTtl
    ) {
        this.decisionStore = Objects.requireNonNull(
            decisionStore,
            "decisionStore"
        );
        this.materializer = Objects.requireNonNull(
            materializer,
            "materializer"
        );
        this.ownershipFactory = Objects.requireNonNull(
            ownershipFactory,
            "ownershipFactory"
        );
        this.fragmentsFactory = Objects.requireNonNull(
            fragmentsFactory,
            "fragmentsFactory"
        );
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.publisherHandle = requireHandle(
            publisherHandle,
            "bimpublisher_"
        );
        this.reservationTtl = Objects.requireNonNull(
            reservationTtl,
            "reservationTtl"
        );
        if (reservationTtl.isZero()
            || reservationTtl.isNegative()
            || reservationTtl.compareTo(Duration.ofMinutes(30)) > 0) {
            throw new IllegalArgumentException(
                "publication reservation TTL must be between zero and 30 minutes"
            );
        }
    }

    @Override
    public PublicationDecision accept(Candidate candidate) {
        Candidate safe = Objects.requireNonNull(candidate, "candidate");
        String semanticDigest = safe.semanticCandidateDigest();
        Instant now = clock.instant();
        BimWorkerPublicationDecisionStorePort.Reservation reservation =
            Objects.requireNonNull(
                decisionStore.reserve(
                    new BimWorkerPublicationDecisionStorePort.ReserveCommand(
                        safe.commandHandle(),
                        safe.batchHandle(),
                        semanticDigest,
                        publisherHandle,
                        now,
                        now.plus(reservationTtl)
                    )
                ),
                "publication reservation"
            );
        requireReservationIdentity(safe, semanticDigest, reservation);
        return switch (reservation.state()) {
            case ACCEPTED -> decision(safe, PublicationState.ALREADY_ACCEPTED);
            case REJECTED, CONFLICT -> decision(
                safe,
                PublicationState.REJECTED
            );
            case IN_PROGRESS -> decision(
                safe,
                PublicationState.OUTCOME_UNKNOWN
            );
            case ACQUIRED -> publishAcquired(
                safe,
                semanticDigest,
                reservation.reservationHandle()
            );
        };
    }

    @Override
    public Optional<PublicationDecision> resolve(PublicationQuery query) {
        PublicationQuery safe = Objects.requireNonNull(query, "query");
        return decisionStore.reconcile(
            new BimWorkerPublicationDecisionStorePort.ResolveQuery(
                safe.commandHandle(),
                safe.batchHandle()
            ),
            clock.instant()
        ).map(stored -> {
            requireStoredIdentity(safe, stored);
            PublicationState state = switch (stored.state()) {
                case ACCEPTED -> PublicationState.ACCEPTED;
                case REJECTED -> PublicationState.REJECTED;
                case PENDING, OUTCOME_UNKNOWN ->
                    PublicationState.OUTCOME_UNKNOWN;
            };
            return new PublicationDecision(
                safe.commandHandle(),
                safe.batchHandle(),
                state
            );
        });
    }

    private PublicationDecision publishAcquired(
        Candidate candidate,
        String semanticDigest,
        String reservationHandle
    ) {
        RemoteVerifiedBimArtifactMaterializer.MaterializedPackage local = null;
        String stage = "OWNERSHIP";
        try {
            BimLwV2AttemptOwnershipProbe ownership = Objects.requireNonNull(
                ownershipFactory.create(candidate.authorization()),
                "ownership probe"
            );
            ownership = fencedOwnership(
                candidate,
                semanticDigest,
                reservationHandle,
                ownership
            );
            ownership.assertOwned();
            stage = "MATERIALIZATION";
            local = materializer.materialize(
                candidate,
                ownership,
                reservationHandle
            );
            ownership.assertOwned();
            stage = "FRAGMENTS_PROBE";
            BimArtifactSemanticValidator.FragmentsProbe fragments =
                Objects.requireNonNull(
                    fragmentsFactory.create(
                        local.packageRoot(),
                        candidate.authorization(),
                        ownership
                    ),
                    "fragments probe"
                );
            ownership.assertOwned();
            stage = "READY_PUBLICATION";
            publisher.publish(new BimLwV2CandidatePublicationPort.Command(
                claim(candidate),
                candidate.authorization().leaseOwner(),
                local.packageRoot(),
                fragments,
                ownership
            ));
            stage = "DECISION_COMMIT";
            BimWorkerPublicationDecisionStorePort.Decision stored =
                decisionStore.accepted(transition(
                    candidate,
                    semanticDigest,
                    reservationHandle,
                    ACCEPTED
                ));
            requireTransitionIdentity(
                candidate,
                semanticDigest,
                stored,
                BimWorkerPublicationDecisionStorePort.DecisionState.ACCEPTED
            );
            cleanupQuietly(local);
            return decision(candidate, PublicationState.ACCEPTED);
        } catch (PublicationReservationLostException lost) {
            // A newer publisher may now own the reservation-specific work.
            // Do not mutate the decision ledger or delete any local package.
            return decision(candidate, PublicationState.OUTCOME_UNKNOWN);
        } catch (BimWorkerPublicationMaterializationException failure) {
            if (failure.deterministic()) {
                recordRejected(
                    candidate,
                    semanticDigest,
                    reservationHandle,
                    failure.code()
                );
                cleanupQuietly(local);
                return decision(candidate, PublicationState.REJECTED);
            }
            return recordUnknown(
                candidate,
                semanticDigest,
                reservationHandle,
                failure.code()
            );
        } catch (BimLwV2PublicationException failure) {
            logSafePublicationFailure(stage, failure);
            if (failure.ownershipLost()
                || failure.disposition()
                    == BimLwV2PublicationException.Disposition.FINAL) {
                recordRejected(
                    candidate,
                    semanticDigest,
                    reservationHandle,
                    safeDeterministicFailureCode(failure)
                );
                cleanupQuietly(local);
                return decision(candidate, PublicationState.REJECTED);
            }
            return recordUnknown(
                candidate,
                semanticDigest,
                reservationHandle,
                OUTCOME_UNKNOWN
            );
        } catch (RuntimeException failure) {
            logSafePublicationFailure(stage, failure);
            return recordUnknown(
                candidate,
                semanticDigest,
                reservationHandle,
                OUTCOME_UNKNOWN
            );
        }
    }

    private static void logSafePublicationFailure(
        String stage,
        RuntimeException failure
    ) {
        if (failure instanceof BimLwV2PublicationException publication) {
            Throwable cause = publication.getCause();
            String causeCode = safeCauseCode(cause);
            LOGGER.warn(
                "Remote BIM artifact publication needs reconciliation "
                    + "(stage={}, code={}, boundary={}, disposition={}, cause={}).",
                stage,
                publication.code(),
                publication.boundary(),
                publication.disposition(),
                causeCode
            );
            return;
        }
        LOGGER.warn(
            "Remote BIM artifact publication needs reconciliation "
                + "(stage={}, error={}).",
            stage,
            failure.getClass().getSimpleName()
        );
    }

    private static String safeDeterministicFailureCode(
        BimLwV2PublicationException failure
    ) {
        return safeCauseCode(failure.getCause());
    }

    private static String safeCauseCode(Throwable cause) {
        if (cause == null) {
            return REJECTED;
        }
        if (cause instanceof BusinessException business) {
            return business.getCode();
        }
        if (cause instanceof BimArtifactValidationException validation) {
            return validation.failureCode();
        }
        return cause.getClass().getSimpleName();
    }

    private BimLwV2AttemptOwnershipProbe fencedOwnership(
        Candidate candidate,
        String semanticDigest,
        String reservationHandle,
        BimLwV2AttemptOwnershipProbe attemptOwnership
    ) {
        return () -> {
            attemptOwnership.assertOwned();
            Instant renewedAt = clock.instant();
            BimWorkerPublicationDecisionStorePort.ReservationLease lease;
            try {
                lease = Objects.requireNonNull(
                    decisionStore.renew(
                        new BimWorkerPublicationDecisionStorePort.LeaseRenewal(
                            candidate.commandHandle(),
                            candidate.batchHandle(),
                            semanticDigest,
                            publisherHandle,
                            reservationHandle,
                            renewedAt,
                            renewedAt.plus(reservationTtl)
                        )
                    ),
                    "publication reservation lease"
                );
            } catch (RuntimeException failure) {
                throw new PublicationReservationLostException(failure);
            }
            requireLeaseIdentity(
                candidate,
                semanticDigest,
                reservationHandle,
                lease
            );
            attemptOwnership.assertOwned();
        };
    }

    private PublicationDecision recordUnknown(
        Candidate candidate,
        String semanticDigest,
        String reservationHandle,
        String reason
    ) {
        BimWorkerPublicationDecisionStorePort.Decision stored =
            decisionStore.outcomeUnknown(transition(
                candidate,
                semanticDigest,
                reservationHandle,
                safeReason(reason, OUTCOME_UNKNOWN)
            ));
        requireTransitionIdentity(
            candidate,
            semanticDigest,
            stored,
            BimWorkerPublicationDecisionStorePort.DecisionState.OUTCOME_UNKNOWN
        );
        return decision(candidate, PublicationState.OUTCOME_UNKNOWN);
    }

    private void recordRejected(
        Candidate candidate,
        String semanticDigest,
        String reservationHandle,
        String reason
    ) {
        BimWorkerPublicationDecisionStorePort.Decision stored =
            decisionStore.rejected(transition(
                candidate,
                semanticDigest,
                reservationHandle,
                safeReason(reason, REJECTED)
            ));
        requireTransitionIdentity(
            candidate,
            semanticDigest,
            stored,
            BimWorkerPublicationDecisionStorePort.DecisionState.REJECTED
        );
    }

    private BimWorkerPublicationDecisionStorePort.Transition transition(
        Candidate candidate,
        String semanticDigest,
        String reservationHandle,
        String reason
    ) {
        return new BimWorkerPublicationDecisionStorePort.Transition(
            candidate.commandHandle(),
            candidate.batchHandle(),
            semanticDigest,
            publisherHandle,
            reservationHandle,
            clock.instant(),
            safeReason(reason, OUTCOME_UNKNOWN)
        );
    }

    private static BimLwV2AttemptClaim claim(Candidate candidate) {
        return new BimLwV2AttemptClaim(
            candidate.attemptId(),
            candidate.jobId(),
            candidate.binding().leaseEpoch(),
            candidate.authorization().fencingToken()
        );
    }

    private void cleanupQuietly(
        RemoteVerifiedBimArtifactMaterializer.MaterializedPackage local
    ) {
        if (local == null) return;
        try {
            materializer.cleanup(local.packageRoot());
        } catch (RuntimeException ignored) {
            // READY/rejection decision remains authoritative; janitor can retry.
        }
    }

    private static void requireReservationIdentity(
        Candidate candidate,
        String semanticDigest,
        BimWorkerPublicationDecisionStorePort.Reservation reservation
    ) {
        if (!candidate.commandHandle().equals(reservation.commandHandle())) {
            throw new IllegalStateException(
                "publication reservation identity is not exact"
            );
        }
        if (reservation.state()
            == BimWorkerPublicationDecisionStorePort.ReservationState.CONFLICT) {
            return;
        }
        if (!candidate.batchHandle().equals(reservation.batchHandle())
            || !semanticDigest.equals(reservation.semanticCandidateDigest())) {
            throw new IllegalStateException(
                "publication reservation identity is not exact"
            );
        }
    }

    private static void requireLeaseIdentity(
        Candidate candidate,
        String semanticDigest,
        String reservationHandle,
        BimWorkerPublicationDecisionStorePort.ReservationLease lease
    ) {
        if (!candidate.commandHandle().equals(lease.commandHandle())
            || !candidate.batchHandle().equals(lease.batchHandle())
            || !semanticDigest.equals(lease.semanticCandidateDigest())
            || !reservationHandle.equals(lease.reservationHandle())) {
            throw new PublicationReservationLostException(
                new IllegalStateException(
                    "publication reservation lease identity is not exact"
                )
            );
        }
    }

    private static void requireStoredIdentity(
        PublicationQuery query,
        BimWorkerPublicationDecisionStorePort.Decision stored
    ) {
        if (!query.commandHandle().equals(stored.commandHandle())
            || !query.batchHandle().equals(stored.batchHandle())) {
            throw new IllegalStateException(
                "publication decision identity is not exact"
            );
        }
    }

    private static void requireTransitionIdentity(
        Candidate candidate,
        String semanticDigest,
        BimWorkerPublicationDecisionStorePort.Decision stored,
        BimWorkerPublicationDecisionStorePort.DecisionState expectedState
    ) {
        if (!candidate.commandHandle().equals(stored.commandHandle())
            || !candidate.batchHandle().equals(stored.batchHandle())
            || !semanticDigest.equals(stored.semanticCandidateDigest())
            || stored.state() != expectedState) {
            throw new IllegalStateException(
                "publication transition identity is not exact"
            );
        }
    }

    private static PublicationDecision decision(
        Candidate candidate,
        PublicationState state
    ) {
        return new PublicationDecision(
            candidate.commandHandle(),
            candidate.batchHandle(),
            state
        );
    }

    private static String safeReason(String candidate, String fallback) {
        return candidate != null && candidate.matches("[A-Z0-9_]{2,128}")
            ? candidate
            : fallback;
    }

    private static CandidatePublisher orchestratorPublisher(
        BimLwV2CandidatePublicationOrchestrator orchestrator
    ) {
        BimLwV2CandidatePublicationOrchestrator safe = Objects.requireNonNull(
            orchestrator,
            "orchestrator"
        );
        return command -> safe.publish(
            new BimLwV2CandidatePublicationOrchestrator.Command(
                command.claim(),
                command.leaseOwner(),
                command.packageRoot(),
                command.fragmentsProbe(),
                command.ownershipProbe()::assertOwned
            )
        );
    }

    private static String requireHandle(String value, String prefix) {
        if (value == null
            || !value.matches(java.util.regex.Pattern.quote(prefix)
                + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException("publisherHandle is invalid");
        }
        return value;
    }

    @FunctionalInterface
    interface CandidatePublisher {
        void publish(BimLwV2CandidatePublicationPort.Command command);
    }

    private static final class PublicationReservationLostException
        extends IllegalStateException {

        private PublicationReservationLostException(Throwable cause) {
            super("publication reservation is no longer owned", cause);
        }
    }
}
