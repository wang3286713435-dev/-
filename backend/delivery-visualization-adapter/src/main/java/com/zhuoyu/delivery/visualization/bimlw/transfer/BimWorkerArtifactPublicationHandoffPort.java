package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;

/** Accepts a fully server-verified candidate for the existing publication chain. */
public interface BimWorkerArtifactPublicationHandoffPort {

    /**
     * Persistently decides one publication command.
     *
     * <p>The implementation must be idempotent by {@code commandHandle} across
     * process restarts and service instances. Repeating the same semantic
     * candidate returns {@link PublicationState#ALREADY_ACCEPTED}; a conflicting
     * candidate is rejected. A transport failure after commit may be represented
     * by {@link PublicationState#OUTCOME_UNKNOWN} or by throwing a runtime
     * exception, and must be recoverable by retrying the same command.</p>
     */
    PublicationDecision accept(Candidate candidate);

    /** Resolves a previous command before a candidate is re-read or moved. */
    Optional<PublicationDecision> resolve(PublicationQuery query);

    record PublicationQuery(String commandHandle, String batchHandle) {
        public PublicationQuery {
            if (commandHandle == null
                || !commandHandle.matches("bimcmd_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("commandHandle is invalid");
            }
            if (batchHandle == null
                || !batchHandle.matches("bimbatch_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("batchHandle is invalid");
            }
        }
    }

    enum PublicationState {
        ACCEPTED,
        ALREADY_ACCEPTED,
        REJECTED,
        OUTCOME_UNKNOWN
    }

    record PublicationDecision(
        String commandHandle,
        String batchHandle,
        PublicationState state
    ) {
        public PublicationDecision {
            if (commandHandle == null
                || !commandHandle.matches("bimcmd_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("commandHandle is invalid");
            }
            if (batchHandle == null
                || !batchHandle.matches("bimbatch_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("batchHandle is invalid");
            }
            state = Objects.requireNonNull(state, "state");
        }
    }

    record Candidate(
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorization,
        String batchHandle,
        String commandHandle,
        String inventoryDigest,
        BimWorkerArtifactStagingPort.VerifiedBatch verifiedBatch,
        Instant acceptedAt
    ) {
        public Candidate {
            authorization = Objects.requireNonNull(
                authorization,
                "authorization"
            );
            if (batchHandle == null
                || !batchHandle.matches("bimbatch_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("batchHandle is invalid");
            }
            if (commandHandle == null
                || !commandHandle.matches("bimcmd_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("commandHandle is invalid");
            }
            if (inventoryDigest == null
                || !inventoryDigest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("inventoryDigest is invalid");
            }
            verifiedBatch = Objects.requireNonNull(
                verifiedBatch,
                "verifiedBatch"
            );
            acceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt");
        }

        public long attemptId() {
            return authorization.attemptId();
        }

        public long jobId() {
            return authorization.jobId();
        }

        public BimWorkerProtocolV1.WorkerBinding binding() {
            return authorization.binding();
        }

        public BimWorkerAttemptContracts.SourceDescriptor source() {
            return authorization.source();
        }

        /** Stable identity excluding acceptedAt and renewable lease timestamps. */
        public String semanticCandidateDigest() {
            StringBuilder canonical = new StringBuilder()
                .append(attemptId()).append('\n')
                .append(jobId()).append('\n')
                .append(binding().nodeId()).append('\n')
                .append(binding().attemptHandle()).append('\n')
                .append(binding().leaseEpoch()).append('\n')
                .append(binding().fencingTokenDigest()).append('\n')
                .append(source().sourceBindingDigest()).append('\n')
                .append(batchHandle).append('\n')
                .append(commandHandle).append('\n')
                .append(inventoryDigest).append('\n');
            verifiedBatch.members().stream()
                .sorted(java.util.Comparator.comparing(member ->
                    member.slot().name()))
                .forEach(member -> canonical
                    .append(member.slot().name()).append('|')
                    .append(member.objectHandle()).append('|')
                    .append(member.sizeBytes()).append('|')
                    .append(member.contentSha256()).append('|')
                    .append(member.mimeType()).append('\n'));
            try {
                return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                        canonical.toString().getBytes(StandardCharsets.UTF_8)
                    )
                );
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(
                    "SHA-256 is unavailable",
                    impossible
                );
            }
        }
    }
}
