package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class BimWorkerStaleBindingMaintenancePolicyTest {

    private static final Instant NOW = Instant.parse("2026-08-14T00:00:00Z");

    @Test
    void revokesOnlyAnExpiredTerminalBindingWithSuccessfulCleanupAck() {
        assertThat(BimWorkerStaleBindingMaintenancePolicy.decide(snapshot()))
            .isEqualTo(BimWorkerStaleBindingMaintenancePolicy.Decision.REVOKE);
    }

    @Test
    void rejectsActiveAttemptArtifactOrMissingCleanupEvidence() {
        assertRejected(snapshot().withAttemptStatus("RUNNING"), "terminal");
        assertRejected(snapshot().withAttemptStatus("SUPERSEDED"), "terminal");
        assertRejected(snapshot().withArtifactCount(1), "artifact");
        assertRejected(snapshot().withCleanupResult("FAILED"), "cleanup");
    }

    @Test
    void rejectsScopeDriftAndAnUnexpiredLease() {
        assertRejected(snapshot().withActualAttemptId(3L), "scope");
        assertRejected(snapshot().withLeaseExpiresAt(NOW.plusSeconds(1)), "lease");
    }

    @Test
    void recognizesAnExactIdempotentReplay() {
        assertThat(BimWorkerStaleBindingMaintenancePolicy.decide(
            snapshot().withBindingState("REVOKED")
                .withRevocationReason("STALE_TERMINAL_CLEANUP_ACKNOWLEDGED")
        )).isEqualTo(BimWorkerStaleBindingMaintenancePolicy.Decision.ALREADY_REVOKED);
    }

    private static void assertRejected(
        BimWorkerStaleBindingMaintenancePolicy.Snapshot snapshot,
        String message
    ) {
        assertThatThrownBy(() -> BimWorkerStaleBindingMaintenancePolicy.decide(snapshot))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(message);
    }

    private static BimWorkerStaleBindingMaintenancePolicy.Snapshot snapshot() {
        return new BimWorkerStaleBindingMaintenancePolicy.Snapshot(
            1L, 505L, 1L, 2L, 7L,
            1L, 505L, 1L, 2L, 7L,
            "ACTIVE", null, "RETRYABLE_FAILED", NOW.minusSeconds(30),
            "DELETED", 0, NOW
        );
    }
}
