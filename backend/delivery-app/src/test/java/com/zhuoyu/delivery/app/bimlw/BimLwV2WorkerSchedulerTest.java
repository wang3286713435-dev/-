package com.zhuoyu.delivery.app.bimlw;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2WorkerLoop;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BimLwV2WorkerSchedulerTest {

    @Test
    void tickInvokesTheBoundedWorkerLoop() {
        BimLwV2WorkerLoop workerLoop = mock(BimLwV2WorkerLoop.class);

        new BimLwV2WorkerScheduler(workerLoop).tick();

        verify(workerLoop).tick();
    }

    @Test
    void concurrentTicksCannotOverlap() throws Exception {
        BimLwV2WorkerLoop workerLoop = mock(BimLwV2WorkerLoop.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return new BimLwV2WorkerLoop.TickResult(0, 0, 0, false);
        }).when(workerLoop).tick();
        BimLwV2WorkerScheduler scheduler = new BimLwV2WorkerScheduler(workerLoop);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> first = executor.submit(scheduler::tick);
            if (!entered.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("first tick did not enter worker loop");
            }
            Future<?> overlapping = executor.submit(scheduler::tick);
            overlapping.get(5, TimeUnit.SECONDS);
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
        }

        verify(workerLoop, times(1)).tick();
    }
}
