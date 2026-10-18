package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimLwV2LegacyIfcMimeRepairPolicyTest {

    @Test
    void repairsOnlyAnExactUntouchedLegacyIfcJob() {
        assertThat(BimLwV2LegacyIfcMimeRepairPolicy.decide(eligible()))
            .isEqualTo(BimLwV2LegacyIfcMimeRepairPolicy.Decision.REPAIR);
    }

    @Test
    void repeatedExecutionIsIdempotent() {
        assertThat(BimLwV2LegacyIfcMimeRepairPolicy.decide(
            eligible().withMime("application/ifc")
        )).isEqualTo(BimLwV2LegacyIfcMimeRepairPolicy.Decision.ALREADY_REPAIRED);
    }

    @Test
    void rejectsNonIfcAndBindingDrift() {
        assertRejected(eligible().withName("model.rvt"), "IFC");
        assertRejected(eligible().withFileKind("DOCUMENT"), "MODEL");
        assertRejected(eligible().withActualRevisionId(73342L), "binding");
    }

    @Test
    void rejectsAnyExecutionOrPublicationState() {
        assertRejected(eligible().withAttemptCount(1), "attempt");
        assertRejected(eligible().withArtifactCount(1), "artifact");
        assertRejected(eligible().withReadyCount(1), "READY");
        assertRejected(eligible().withAdmissionCount(1), "admission");
    }

    @Test
    void rejectsPartialMimeRepairAndSharedPhysicalObjects() {
        assertRejected(eligible().withRevisionMime("application/ifc"), "MIME");
        assertRejected(eligible().withPhysicalReferenceCount(2), "shared");
    }

    private static void assertRejected(
        BimLwV2LegacyIfcMimeRepairPolicy.Snapshot snapshot,
        String message
    ) {
        assertThatThrownBy(() -> BimLwV2LegacyIfcMimeRepairPolicy.decide(snapshot))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(message);
    }

    private static BimLwV2LegacyIfcMimeRepairPolicy.Snapshot eligible() {
        return new BimLwV2LegacyIfcMimeRepairPolicy.Snapshot(
            1L, 505L, 74L, 18497L, 73341L, 61964L, 11458L,
            505L, 74L, 18497L, 73341L, 61964L, 11458L,
            "PENDING", "MODEL", "model.ifc",
            "a".repeat(64), 1024L,
            "a".repeat(64), 1024L,
            "a".repeat(64), 1024L,
            "a".repeat(64), 1024L,
            "application/octet-stream", "application/octet-stream",
            "application/octet-stream", "application/octet-stream",
            "application/octet-stream",
            0, 0, 0, 0, 1
        );
    }
}
