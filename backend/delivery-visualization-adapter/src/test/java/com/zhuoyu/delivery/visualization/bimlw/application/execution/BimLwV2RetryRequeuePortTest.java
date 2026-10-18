package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class BimLwV2RetryRequeuePortTest {

    @Test
    void retryRequestKeepsBatchAttemptsAndBackoffBounded() {
        var request = new BimLwV2RetryRequeuePort.RetryRequest(
            8,
            3,
            Duration.ofMinutes(1),
            Duration.ofHours(1)
        );

        assertThat(request.maxJobs()).isEqualTo(8);
        assertThat(request.maxAttempts()).isEqualTo(3);
        assertThat(request.backoffForAttemptCount(1))
            .isEqualTo(Duration.ofMinutes(1));
        assertThat(request.backoffForAttemptCount(2))
            .isEqualTo(Duration.ofMinutes(2));
        assertThat(request.backoffForAttemptCount(20))
            .isEqualTo(Duration.ofHours(1));

        assertThatIllegalArgumentException().isThrownBy(() ->
            new BimLwV2RetryRequeuePort.RetryRequest(
                101,
                3,
                Duration.ofMinutes(1),
                Duration.ofHours(1)
            )
        );
        assertThatIllegalArgumentException().isThrownBy(() ->
            new BimLwV2RetryRequeuePort.RetryRequest(
                8,
                1,
                Duration.ofMinutes(1),
                Duration.ofHours(1)
            )
        );
        assertThatIllegalArgumentException().isThrownBy(() ->
            new BimLwV2RetryRequeuePort.RetryRequest(
                8,
                3,
                Duration.ofHours(2),
                Duration.ofHours(1)
            )
        );
    }
}
