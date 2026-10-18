package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import java.time.Instant;
import java.util.Set;

public final class BimWorkerStaleBindingMaintenancePolicy {

    static final String REASON = "STALE_TERMINAL_CLEANUP_ACKNOWLEDGED";
    private static final Set<String> TERMINAL_STATUSES = Set.of(
        "RETRYABLE_FAILED", "FINAL_FAILED", "CANCELED"
    );
    private static final Set<String> SUCCESSFUL_CLEANUP_RESULTS = Set.of(
        "DELETED", "ALREADY_ABSENT"
    );

    private BimWorkerStaleBindingMaintenancePolicy() {
    }

    public static Decision decide(Snapshot snapshot) {
        if (!snapshot.exactScope()) {
            throw rejected("exact binding scope drifted");
        }
        if ("REVOKED".equals(snapshot.bindingState())
            && REASON.equals(snapshot.revocationReason())) {
            return Decision.ALREADY_REVOKED;
        }
        if (!"ACTIVE".equals(snapshot.bindingState())) {
            throw rejected("binding is not ACTIVE");
        }
        if (!TERMINAL_STATUSES.contains(snapshot.attemptStatus())) {
            throw rejected("attempt is not terminal");
        }
        if (snapshot.artifactCount() != 0) {
            throw rejected("attempt already owns an artifact set");
        }
        if (!SUCCESSFUL_CLEANUP_RESULTS.contains(snapshot.cleanupResult())) {
            throw rejected("successful cleanup acknowledgement is required");
        }
        if (snapshot.leaseExpiresAt() == null
            || snapshot.leaseExpiresAt().isAfter(snapshot.now())) {
            throw rejected("binding lease has not expired");
        }
        return Decision.REVOKE;
    }

    private static IllegalStateException rejected(String reason) {
        return new IllegalStateException(
            "BIM worker stale binding maintenance rejected: " + reason
        );
    }

    public enum Decision {
        REVOKE,
        ALREADY_REVOKED
    }

    public record Snapshot(
        long expectedBindingId,
        long expectedProjectId,
        long expectedJobId,
        long expectedAttemptId,
        long expectedRowVersion,
        long actualBindingId,
        long actualProjectId,
        long actualJobId,
        long actualAttemptId,
        long actualRowVersion,
        String bindingState,
        String revocationReason,
        String attemptStatus,
        Instant leaseExpiresAt,
        String cleanupResult,
        int artifactCount,
        Instant now
    ) {
        boolean exactScope() {
            return expectedBindingId > 0
                && expectedBindingId == actualBindingId
                && expectedProjectId == actualProjectId
                && expectedJobId == actualJobId
                && expectedAttemptId == actualAttemptId
                && expectedRowVersion == actualRowVersion;
        }

        Snapshot withActualAttemptId(long value) {
            return copy(actualBindingId, actualProjectId, actualJobId, value,
                actualRowVersion, bindingState, revocationReason, attemptStatus,
                leaseExpiresAt, cleanupResult, artifactCount);
        }

        Snapshot withBindingState(String value) {
            return copy(actualBindingId, actualProjectId, actualJobId, actualAttemptId,
                actualRowVersion, value, revocationReason, attemptStatus,
                leaseExpiresAt, cleanupResult, artifactCount);
        }

        Snapshot withRevocationReason(String value) {
            return copy(actualBindingId, actualProjectId, actualJobId, actualAttemptId,
                actualRowVersion, bindingState, value, attemptStatus,
                leaseExpiresAt, cleanupResult, artifactCount);
        }

        Snapshot withAttemptStatus(String value) {
            return copy(actualBindingId, actualProjectId, actualJobId, actualAttemptId,
                actualRowVersion, bindingState, revocationReason, value,
                leaseExpiresAt, cleanupResult, artifactCount);
        }

        Snapshot withLeaseExpiresAt(Instant value) {
            return copy(actualBindingId, actualProjectId, actualJobId, actualAttemptId,
                actualRowVersion, bindingState, revocationReason, attemptStatus,
                value, cleanupResult, artifactCount);
        }

        Snapshot withCleanupResult(String value) {
            return copy(actualBindingId, actualProjectId, actualJobId, actualAttemptId,
                actualRowVersion, bindingState, revocationReason, attemptStatus,
                leaseExpiresAt, value, artifactCount);
        }

        Snapshot withArtifactCount(int value) {
            return copy(actualBindingId, actualProjectId, actualJobId, actualAttemptId,
                actualRowVersion, bindingState, revocationReason, attemptStatus,
                leaseExpiresAt, cleanupResult, value);
        }

        private Snapshot copy(
            long bindingId,
            long projectId,
            long jobId,
            long attemptId,
            long rowVersion,
            String state,
            String reason,
            String status,
            Instant expiresAt,
            String result,
            int artifacts
        ) {
            return new Snapshot(
                expectedBindingId, expectedProjectId, expectedJobId,
                expectedAttemptId, expectedRowVersion, bindingId, projectId,
                jobId, attemptId, rowVersion, state, reason, status,
                expiresAt, result, artifacts, now
            );
        }
    }
}
