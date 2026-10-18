package com.zhuoyu.delivery.app.bimlw;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryCoordinator;
import org.junit.jupiter.api.Test;

class BimLwV2RetrySchedulerTest {

    @Test
    void tickInvokesTheIndependentRetryCoordinator() {
        BimLwV2RetryCoordinator coordinator = mock(
            BimLwV2RetryCoordinator.class
        );

        new BimLwV2RetryScheduler(coordinator).tick();

        verify(coordinator).tick();
    }
}
