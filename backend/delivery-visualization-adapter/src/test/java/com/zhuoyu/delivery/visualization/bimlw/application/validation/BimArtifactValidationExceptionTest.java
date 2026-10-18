package com.zhuoyu.delivery.visualization.bimlw.application.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimArtifactValidationExceptionTest {

    @Test
    void preservesAnInternalCauseBehindAStableFailureCode() {
        RuntimeException cause = new RuntimeException("private provider detail");

        BimArtifactValidationException failure =
            new BimArtifactValidationException(
                "BIM_LW_PAYLOAD_READ_FAILED",
                cause
            );

        assertThat(failure.failureCode()).isEqualTo(
            "BIM_LW_PAYLOAD_READ_FAILED"
        );
        assertThat(failure).hasMessage("BIM_LW_PAYLOAD_READ_FAILED");
        assertThat(failure.getCause()).isSameAs(cause);
    }

    @Test
    void rejectsAPathLikeOrUnboundedFailureCode() {
        assertThatThrownBy(() -> new BimArtifactValidationException(
            "../../private/provider.log"
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BimArtifactValidationException(
            "A".repeat(129)
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
