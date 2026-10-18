package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BimLwV2RetryAdmissionPortTest {

    @Test
    void exactRetryTargetContainsTheCanonicalModelRevisionAndSource() {
        var target = new BimLwV2RetryAdmissionPort.RetryTarget(
            71L,
            2L,
            11L,
            21L,
            31L,
            41L,
            51L,
            61L,
            "BIM_VIEW",
            "bim-lw-artifact-set/3",
            "worker-build-1",
            "converter-1",
            "a".repeat(64)
        );

        assertThat(target.jobId()).isEqualTo(71L);
        assertThat(target.targetGeneration()).isEqualTo(2L);
        assertThat(target.sourceRevisionObjectId()).isEqualTo(51L);
        assertThat(target.sourceObjectVersionId()).isEqualTo(61L);
        assertThat(target.desiredWorkerBuildId()).isEqualTo("worker-build-1");
    }
}
