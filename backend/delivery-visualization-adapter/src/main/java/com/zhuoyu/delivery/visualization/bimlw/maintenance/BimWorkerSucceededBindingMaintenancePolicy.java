package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import java.time.Duration;
import java.time.Instant;

public final class BimWorkerSucceededBindingMaintenancePolicy {

    static final String REASON = "STALE_SUCCEEDED_PUBLICATION_FINALIZED";
    private static final Duration HEARTBEAT_STALE_AFTER = Duration.ofMinutes(5);

    private BimWorkerSucceededBindingMaintenancePolicy() {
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
        if (!"SUCCEEDED".equals(snapshot.attemptStatus())) {
            throw rejected("attempt is not SUCCEEDED");
        }
        if (!"PAUSED".equals(snapshot.nodeStatus())) {
            throw rejected("worker node is not PAUSED");
        }
        if (snapshot.nodeLastSeenAt() != null
            && snapshot.nodeLastSeenAt().isAfter(
                snapshot.now().minus(HEARTBEAT_STALE_AFTER)
            )) {
            throw rejected("worker heartbeat is still fresh");
        }
        if (snapshot.leaseExpiresAt() == null
            || snapshot.leaseExpiresAt().isAfter(snapshot.now())) {
            throw rejected("binding lease has not expired");
        }
        if (snapshot.artifactCount() != 1 || snapshot.readyArtifactCount() != 1) {
            throw rejected("exact READY artifact set is required");
        }
        if (snapshot.artifactSlotCount() != 8
            || snapshot.verifiedArtifactSlotCount() != 8) {
            throw rejected("all business artifact slots must be VERIFIED");
        }
        if (snapshot.readyPointerCount() != 1) {
            throw rejected("exact current READY pointer is required");
        }
        if (snapshot.uploadSessionCount() != 1
            || snapshot.acceptedUploadSessionCount() != 1) {
            throw rejected("exact accepted upload session is required");
        }
        if (snapshot.uploadMemberCount() != 9
            || snapshot.verifiedUploadMemberCount() != 9) {
            throw rejected("all upload members must be VERIFIED");
        }
        if (snapshot.publicationCount() != 1
            || snapshot.acceptedPublicationCount() != 1) {
            throw rejected("exact accepted publication is required");
        }
        return Decision.REVOKE;
    }

    private static IllegalStateException rejected(String reason) {
        return new IllegalStateException(
            "BIM worker succeeded binding maintenance rejected: " + reason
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
        String nodeStatus,
        Instant nodeLastSeenAt,
        int artifactCount,
        int readyArtifactCount,
        int artifactSlotCount,
        int verifiedArtifactSlotCount,
        int readyPointerCount,
        int uploadSessionCount,
        int acceptedUploadSessionCount,
        int uploadMemberCount,
        int verifiedUploadMemberCount,
        int publicationCount,
        int acceptedPublicationCount,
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
    }
}
