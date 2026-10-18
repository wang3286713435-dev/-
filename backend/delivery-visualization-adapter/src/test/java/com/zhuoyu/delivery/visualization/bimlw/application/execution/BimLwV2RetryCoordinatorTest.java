package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryRequest;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryResult;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BimLwV2RetryCoordinatorTest {

    @Test
    void oneTickDelegatesExactlyOneBoundedRetryBatch() {
        RetryRequest request = new RetryRequest(
            7,
            4,
            Duration.ofMinutes(2),
            Duration.ofHours(1)
        );
        AtomicReference<RetryRequest> captured = new AtomicReference<>();
        BimLwV2RetryRequeuePort port = candidate -> {
            captured.set(candidate);
            return new RetryResult(3, 2);
        };

        RetryResult result = new BimLwV2RetryCoordinator(
            port,
            request
        ).tick();

        assertThat(captured).hasValue(request);
        assertThat(result).isEqualTo(new RetryResult(3, 2));
    }
}
