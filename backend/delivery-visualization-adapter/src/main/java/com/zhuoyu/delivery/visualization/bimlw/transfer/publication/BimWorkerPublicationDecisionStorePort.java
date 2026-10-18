package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Persistent, compare-and-set decision ledger for one remote publication
 * command. Implementations must enforce global uniqueness by command handle and
 * must never replace a command with a different semantic candidate digest.
 */
public interface BimWorkerPublicationDecisionStorePort {

    /**
     * Atomically inserts or leases one command. A matching UNKNOWN decision or
     * expired PENDING reservation may be reacquired; an unexpired matching
     * reservation returns IN_PROGRESS. Any batch or semantic-digest drift for
     * an existing command returns CONFLICT.
     */
    Reservation reserve(ReserveCommand command);

    /**
     * Renews the exact active publication reservation using a database CAS.
     * Callers use this as the publication-side fencing check immediately
     * before each materialization or READY side effect.
     */
    ReservationLease renew(LeaseRenewal command);

    Optional<Decision> resolve(ResolveQuery query);

    /**
     * Resolves one exact command and atomically accepts it when the durable
     * READY pointer, artifact set and outbox already prove publication
     * succeeded. Implementations without a durable evidence ledger may retain
     * read-only resolution semantics.
     */
    default Optional<Decision> reconcile(
        ResolveQuery query,
        Instant reconciledAt
    ) {
        Objects.requireNonNull(reconciledAt, "reconciledAt");
        return resolve(query);
    }

    /**
     * Reconciles the unique publication owned by one exact remote attempt.
     * Recovery uses this only after mTLS node authentication and binding
     * verification, so a restarted worker never needs to persist publication
     * command credentials locally merely to clean its completed workspace.
     */
    default Optional<Decision> reconcileAttempt(
        AttemptResolveQuery query,
        Instant reconciledAt
    ) {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(reconciledAt, "reconciledAt");
        return Optional.empty();
    }

    /** CAS transitions require the exact active reservation handle. */
    Decision accepted(Transition command);

    Decision rejected(Transition command);

    Decision outcomeUnknown(Transition command);

    record ReserveCommand(
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        String publisherHandle,
        Instant reservedAt,
        Instant reservationExpiresAt
    ) {
        public ReserveCommand {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            semanticCandidateDigest = requireDigest(semanticCandidateDigest);
            publisherHandle = requireHandle(publisherHandle, "bimpublisher_");
            reservedAt = Objects.requireNonNull(reservedAt, "reservedAt");
            reservationExpiresAt = Objects.requireNonNull(
                reservationExpiresAt,
                "reservationExpiresAt"
            );
            if (!reservationExpiresAt.isAfter(reservedAt)) {
                throw new IllegalArgumentException(
                    "publication reservation must expire after creation"
                );
            }
        }
    }

    record ResolveQuery(String commandHandle, String batchHandle) {
        public ResolveQuery {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
        }
    }

    record AttemptResolveQuery(
        String attemptHandle,
        String authenticatedNodeId,
        BimWorkerProtocolV1.WorkerBinding binding
    ) {
        public AttemptResolveQuery {
            attemptHandle = requireHandle(attemptHandle, "bimattempt_");
            authenticatedNodeId = requireHandle(
                authenticatedNodeId,
                "bimnode_"
            );
            binding = Objects.requireNonNull(binding, "binding");
            if (!attemptHandle.equals(binding.attemptHandle())
                || !authenticatedNodeId.equals(binding.nodeId())) {
                throw new IllegalArgumentException(
                    "publication attempt binding is invalid"
                );
            }
        }
    }

    record LeaseRenewal(
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        String publisherHandle,
        String reservationHandle,
        Instant renewedAt,
        Instant reservationExpiresAt
    ) {
        public LeaseRenewal {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            semanticCandidateDigest = requireDigest(semanticCandidateDigest);
            publisherHandle = requireHandle(publisherHandle, "bimpublisher_");
            reservationHandle = requireHandle(
                reservationHandle,
                "bimpubreservation_"
            );
            renewedAt = Objects.requireNonNull(renewedAt, "renewedAt");
            reservationExpiresAt = Objects.requireNonNull(
                reservationExpiresAt,
                "reservationExpiresAt"
            );
            if (!reservationExpiresAt.isAfter(renewedAt)) {
                throw new IllegalArgumentException(
                    "publication reservation renewal must extend into the future"
                );
            }
        }
    }

    record ReservationLease(
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        String publisherHandle,
        String reservationHandle,
        Instant reservationExpiresAt
    ) {
        public ReservationLease {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            semanticCandidateDigest = requireDigest(semanticCandidateDigest);
            publisherHandle = requireHandle(publisherHandle, "bimpublisher_");
            reservationHandle = requireHandle(
                reservationHandle,
                "bimpubreservation_"
            );
            reservationExpiresAt = Objects.requireNonNull(
                reservationExpiresAt,
                "reservationExpiresAt"
            );
        }
    }

    record Transition(
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        String publisherHandle,
        String reservationHandle,
        Instant decidedAt,
        String safeReasonCode
    ) {
        public Transition {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            semanticCandidateDigest = requireDigest(semanticCandidateDigest);
            publisherHandle = requireHandle(publisherHandle, "bimpublisher_");
            reservationHandle = requireHandle(
                reservationHandle,
                "bimpubreservation_"
            );
            decidedAt = Objects.requireNonNull(decidedAt, "decidedAt");
            safeReasonCode = requireReasonCode(safeReasonCode);
        }
    }

    enum ReservationState {
        ACQUIRED,
        IN_PROGRESS,
        ACCEPTED,
        REJECTED,
        CONFLICT
    }

    record Reservation(
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        ReservationState state,
        String reservationHandle
    ) {
        public Reservation {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            semanticCandidateDigest = requireDigest(semanticCandidateDigest);
            state = Objects.requireNonNull(state, "state");
            if (state == ReservationState.ACQUIRED) {
                reservationHandle = requireHandle(
                    reservationHandle,
                    "bimpubreservation_"
                );
            } else if (reservationHandle != null) {
                throw new IllegalArgumentException(
                    "only an acquired reservation may expose a reservation handle"
                );
            }
        }
    }

    enum DecisionState {
        PENDING,
        ACCEPTED,
        REJECTED,
        OUTCOME_UNKNOWN
    }

    record Decision(
        String commandHandle,
        String batchHandle,
        String semanticCandidateDigest,
        DecisionState state,
        String safeReasonCode,
        Instant decidedAt
    ) {
        public Decision {
            commandHandle = requireHandle(commandHandle, "bimcmd_");
            batchHandle = requireHandle(batchHandle, "bimbatch_");
            semanticCandidateDigest = requireDigest(semanticCandidateDigest);
            state = Objects.requireNonNull(state, "state");
            safeReasonCode = requireReasonCode(safeReasonCode);
            decidedAt = Objects.requireNonNull(decidedAt, "decidedAt");
        }
    }

    private static String requireHandle(String value, String prefix) {
        if (value == null
            || !value.matches(java.util.regex.Pattern.quote(prefix)
                + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException("opaque handle is invalid");
        }
        return value;
    }

    private static String requireDigest(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("semantic digest is invalid");
        }
        return value;
    }

    private static String requireReasonCode(String value) {
        String safe = Objects.requireNonNull(value, "safeReasonCode").trim();
        if (!safe.matches("[A-Z0-9_]{2,128}")) {
            throw new IllegalArgumentException("safeReasonCode is invalid");
        }
        return safe;
    }
}
