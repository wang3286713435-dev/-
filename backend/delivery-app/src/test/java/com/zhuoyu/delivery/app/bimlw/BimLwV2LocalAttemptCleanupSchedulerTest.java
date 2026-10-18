package com.zhuoyu.delivery.app.bimlw;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2LocalAttemptCleanupService;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class BimLwV2LocalAttemptCleanupSchedulerTest {

    @Test
    void controlledSchedulerDelegatesWithBoundedConfiguration() {
        BimLwV2LocalAttemptCleanupService cleanup = mock(
            BimLwV2LocalAttemptCleanupService.class
        );
        BimLwV2WorkerProperties properties = mock(
            BimLwV2WorkerProperties.class
        );
        when(properties.getLocalCleanupBatchSize()).thenReturn(25);
        when(properties.getLocalCleanupLeaseDuration()).thenReturn(
            Duration.ofMinutes(2)
        );
        when(cleanup.reap(25, 120L)).thenReturn(
            new BimLwV2LocalAttemptCleanupService.CleanupResult(
                0,
                0,
                0,
                0
            )
        );

        new BimLwV2LocalAttemptCleanupScheduler(
            cleanup,
            properties
        ).tick();

        verify(cleanup).reap(25, 120L);
    }
}
