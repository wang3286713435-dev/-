package com.zhuoyu.delivery.datasteward.nas.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ObjectPrimaryCutoverPolicyTest {

    private final ObjectPrimaryCutoverPolicy policy = new ObjectPrimaryCutoverPolicy();

    @Test
    void residualNasOnlyAndRepairFilesDoNotBlockPerFileCutover() {
        ObjectPrimaryCutoverPolicy.Decision decision = policy.evaluate(new ObjectPrimaryCutoverPolicy.Input(
            true,
            "LEGACY_HYBRID",
            "LEGACY_COMPATIBLE",
            7L,
            81_453L,
            4_135L,
            12L,
            0L,
            0L
        ));

        assertThat(decision.eligible()).isTrue();
        assertThat(decision.alreadyCutOver()).isFalse();
        assertThat(decision.nextGeneration()).isEqualTo(8L);
        assertThat(decision.blockerCodes()).isEmpty();
    }

    @Test
    void structuralDirectoryProblemsFailClosed() {
        ObjectPrimaryCutoverPolicy.Decision decision = policy.evaluate(new ObjectPrimaryCutoverPolicy.Input(
            true,
            "LEGACY_HYBRID",
            "LEGACY_COMPATIBLE",
            2L,
            10L,
            3L,
            0L,
            1L,
            2L
        ));

        assertThat(decision.eligible()).isFalse();
        assertThat(decision.blockerCodes()).containsExactly(
            "LOGICAL_DIRECTORY_CONFLICT",
            "LOGICAL_DIRECTORY_MAPPING_MISSING"
        );
    }

    @Test
    void objectPrimaryReadyWorkspaceIsIdempotent() {
        ObjectPrimaryCutoverPolicy.Decision decision = policy.evaluate(new ObjectPrimaryCutoverPolicy.Input(
            true,
            "OBJECT_PRIMARY",
            "READY",
            4L,
            10L,
            1L,
            0L,
            0L,
            0L
        ));

        assertThat(decision.eligible()).isTrue();
        assertThat(decision.alreadyCutOver()).isTrue();
        assertThat(decision.nextGeneration()).isEqualTo(4L);
    }
}
