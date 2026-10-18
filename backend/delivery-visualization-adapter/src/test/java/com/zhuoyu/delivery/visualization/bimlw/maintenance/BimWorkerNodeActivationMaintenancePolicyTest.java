package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class BimWorkerNodeActivationMaintenancePolicyTest {

    @Test
    void activatesOnlyAnExactlyFencedPausedNode() {
        assertThat(BimWorkerNodeActivationMaintenancePolicy.decide(snapshot()))
            .isEqualTo(BimWorkerNodeActivationMaintenancePolicy.Decision.ACTIVATE);
    }

    @Test
    void rejectsIdentityStatusCertificateCapacityAndBindingDrift() {
        assertRejected(snapshot().withNodeHandle("bimnode_" + "b".repeat(64)), "handle");
        assertRejected(snapshot().withStatus("ACTIVE"), "PAUSED");
        assertRejected(snapshot().withNodeKind("LINUX_CONTAINER"), "Windows");
        assertRejected(snapshot().withRowVersion(12L), "row version");
        assertRejected(snapshot().withMaxConcurrency(2), "concurrency");
        assertRejected(snapshot().withActiveCertificateCount(0), "certificate");
        assertRejected(snapshot().withActiveCertificateCount(2), "certificate");
        assertRejected(snapshot().withActiveBindingCount(1), "binding");
    }

    private static void assertRejected(
        BimWorkerNodeActivationMaintenancePolicy.Snapshot snapshot,
        String message
    ) {
        IllegalStateException failure = assertThrows(
            IllegalStateException.class,
            () -> BimWorkerNodeActivationMaintenancePolicy.decide(snapshot)
        );
        assertThat(failure).hasMessageContaining(message);
    }

    private static BimWorkerNodeActivationMaintenancePolicy.Snapshot snapshot() {
        String handle = "bimnode_" + "a".repeat(64);
        return new BimWorkerNodeActivationMaintenancePolicy.Snapshot(
            2L, handle, 11L, 1,
            2L, handle, "PAUSED", "WINDOWS_ONE_STOP", 11L, 1, 1, 0
        );
    }
}
