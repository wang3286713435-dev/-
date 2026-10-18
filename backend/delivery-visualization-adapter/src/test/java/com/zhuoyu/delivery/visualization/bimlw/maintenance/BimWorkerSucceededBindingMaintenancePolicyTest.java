package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class BimWorkerSucceededBindingMaintenancePolicyTest {

    private static final Instant NOW = Instant.parse("2026-08-29T00:00:00Z");

    @Test
    void revokesOnlyAnExpiredBindingBackedByACompleteReadyPublication() {
        assertThat(BimWorkerSucceededBindingMaintenancePolicy.decide(snapshot()))
            .isEqualTo(BimWorkerSucceededBindingMaintenancePolicy.Decision.REVOKE);
    }

    @Test
    void rejectsScopeDriftLiveWorkersAndUnexpiredLeases() {
        assertRejected(snapshot(7L, "PAUSED", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 1, 8, 8, 1, 1, 1, 9, 9, 1, 1), "scope");
        assertRejected(snapshot(6L, "ACTIVE", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 1, 8, 8, 1, 1, 1, 9, 9, 1, 1), "PAUSED");
        assertRejected(snapshot(6L, "PAUSED", NOW.minusSeconds(60),
            NOW.minusSeconds(3600), 1, 1, 8, 8, 1, 1, 1, 9, 9, 1, 1), "fresh");
        assertRejected(snapshot(6L, "PAUSED", NOW.minusSeconds(3600),
            NOW.plusSeconds(1), 1, 1, 8, 8, 1, 1, 1, 9, 9, 1, 1), "lease");
    }

    @Test
    void rejectsIncompleteReadyPublicationEvidence() {
        assertRejected(snapshot(6L, "PAUSED", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 0, 8, 8, 1, 1, 1, 9, 9, 1, 1), "READY");
        assertRejected(snapshot(6L, "PAUSED", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 1, 8, 7, 1, 1, 1, 9, 9, 1, 1), "artifact slots");
        assertRejected(snapshot(6L, "PAUSED", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 1, 8, 8, 0, 1, 1, 9, 9, 1, 1), "pointer");
        assertRejected(snapshot(6L, "PAUSED", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 1, 8, 8, 1, 1, 0, 9, 9, 1, 1), "session");
        assertRejected(snapshot(6L, "PAUSED", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 1, 8, 8, 1, 1, 1, 9, 8, 1, 1), "members");
        assertRejected(snapshot(6L, "PAUSED", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 1, 8, 8, 1, 1, 1, 9, 9, 1, 0), "publication");
    }

    @Test
    void recognizesOnlyTheExactAuditedReplay() {
        var replay = snapshot("REVOKED", "STALE_SUCCEEDED_PUBLICATION_FINALIZED");

        assertThat(BimWorkerSucceededBindingMaintenancePolicy.decide(replay))
            .isEqualTo(BimWorkerSucceededBindingMaintenancePolicy.Decision.ALREADY_REVOKED);
        assertRejected(snapshot("REVOKED", "OTHER_REASON"), "ACTIVE");
    }

    private static void assertRejected(
        BimWorkerSucceededBindingMaintenancePolicy.Snapshot snapshot,
        String message
    ) {
        assertThatThrownBy(() -> BimWorkerSucceededBindingMaintenancePolicy.decide(snapshot))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(message);
    }

    private static BimWorkerSucceededBindingMaintenancePolicy.Snapshot snapshot() {
        return snapshot(6L, "PAUSED", NOW.minusSeconds(3600),
            NOW.minusSeconds(3600), 1, 1, 8, 8, 1, 1, 1, 9, 9, 1, 1);
    }

    private static BimWorkerSucceededBindingMaintenancePolicy.Snapshot snapshot(
        String state,
        String reason
    ) {
        return new BimWorkerSucceededBindingMaintenancePolicy.Snapshot(
            6L, 505L, 3L, 6L, 4L,
            6L, 505L, 3L, 6L, 4L,
            state, reason, "SUCCEEDED", NOW.minusSeconds(3600),
            "PAUSED", NOW.minusSeconds(3600),
            1, 1, 8, 8, 1, 1, 1, 9, 9, 1, 1, NOW
        );
    }

    private static BimWorkerSucceededBindingMaintenancePolicy.Snapshot snapshot(
        long actualBindingId,
        String nodeStatus,
        Instant nodeLastSeenAt,
        Instant leaseExpiresAt,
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
        int acceptedPublicationCount
    ) {
        return new BimWorkerSucceededBindingMaintenancePolicy.Snapshot(
            6L, 505L, 3L, 6L, 4L,
            actualBindingId, 505L, 3L, 6L, 4L,
            "ACTIVE", null, "SUCCEEDED", leaseExpiresAt,
            nodeStatus, nodeLastSeenAt,
            artifactCount, readyArtifactCount,
            artifactSlotCount, verifiedArtifactSlotCount,
            readyPointerCount, uploadSessionCount, acceptedUploadSessionCount,
            uploadMemberCount, verifiedUploadMemberCount,
            publicationCount, acceptedPublicationCount, NOW
        );
    }
}
