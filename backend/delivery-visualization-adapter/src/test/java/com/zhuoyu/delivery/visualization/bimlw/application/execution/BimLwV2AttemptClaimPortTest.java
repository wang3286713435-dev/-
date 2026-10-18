package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimLwV2AttemptClaimPortTest {

    @Test
    void rejectsAProviderTheExecutionServiceCannotRun() {
        assertThatThrownBy(() -> new BimLwV2AttemptClaimPort.ClaimRequest(
            1,
            "COMMERCIAL_CLOUD",
            "worker-build-1",
            "converter-1",
            "sha256:pinned-provider-image",
            "a".repeat(64),
            "bim-worker",
            300
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("provider");
    }

    @Test
    void rejectsAnUnboundedClaimBatch() {
        assertThatThrownBy(() -> new BimLwV2AttemptClaimPort.ClaimRequest(
            101,
            "IFC_OPEN_SOURCE",
            "worker-build-1",
            "converter-1",
            "sha256:pinned-provider-image",
            "a".repeat(64),
            "bim-worker",
            300
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("batch");
    }
}
