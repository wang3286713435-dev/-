package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class NasCopyCleanupDeadlineCloserTest {
    @Test void cancelledDoneFutureCannotHideCallbackAndCloseRestoresInterrupt() throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = mock(ScheduledExecutorService.class);
        var future = mock(ScheduledFuture.class);
        var callback = new AtomicReference<Runnable>();
        when(timer.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.NANOSECONDS)))
            .thenAnswer(call -> { callback.set(call.getArgument(0)); return future; });
        when(future.isDone()).thenReturn(true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        when(future.cancel(false)).thenAnswer(call -> { cancelled.countDown(); return true; });
        var calls = new AtomicInteger();
        var threads = Executors.newFixedThreadPool(2);
        var parent = gate.open(FileWorkGate.Kind.CLEANUP);
        var closer = new NasCopyCleanupDeadlineCloser(gate, timer, () -> {
            calls.incrementAndGet(); entered.countDown();
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException ignored) { }
            }
            try (var nested = gate.open(FileWorkGate.Kind.SOURCE_IO)) {
                assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            }
        }, System.nanoTime());
        try {
            var running = threads.submit(callback.get());
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            gate.drain(); parent.close();
            var closing = threads.submit(() -> {
                Thread.currentThread().interrupt();
                closer.close();
                return Thread.currentThread().isInterrupted();
            });
            assertThat(cancelled.await(3, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> closing.get(100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            release.countDown(); running.get(3, TimeUnit.SECONDS);
            assertThat(closing.get(3, TimeUnit.SECONDS)).isTrue();
            callback.get().run();
            assertThat(calls.get()).isEqualTo(1);
            assertThat(gate.snapshot().activeWork()).isZero();
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        } finally {
            release.countDown(); closer.close(); parent.close(); threads.shutdownNow();
            assertThat(threads.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void closingBeforeExecutionPreventsLateCallbackWithoutLeakingPermit() {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = mock(ScheduledExecutorService.class);
        var future = mock(ScheduledFuture.class);
        var callback = new AtomicReference<Runnable>();
        var calls = new AtomicInteger();
        when(timer.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.NANOSECONDS)))
            .thenAnswer(call -> { callback.set(call.getArgument(0)); return future; });
        try (var parent = gate.open(FileWorkGate.Kind.CLEANUP)) {
            var closer = new NasCopyCleanupDeadlineCloser(gate, timer, calls::incrementAndGet, System.nanoTime());
            assertThat(gate.snapshot().activeWork()).isEqualTo(2);
            closer.close(); closer.close(); callback.get().run();
            assertThat(calls.get()).isZero();
            assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            verify(future, never()).cancel(true);
        }
        assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }

    @Test void rejectedScheduleReleasesReservedChildAndShutsDownOnlyItsTimer() {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = mock(ScheduledExecutorService.class);
        when(timer.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.NANOSECONDS)))
            .thenThrow(new RejectedExecutionException("isolated rejection"));
        try (var parent = gate.open(FileWorkGate.Kind.CLEANUP)) {
            assertThatThrownBy(() -> new NasCopyCleanupDeadlineCloser(gate, timer, () -> { }, System.nanoTime()))
                .isInstanceOf(RejectedExecutionException.class);
            assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            verify(timer).shutdown();
        }
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void closedGateDoesNotScheduleOrRunAction() {
        var gate = new FileWorkGate(FileWorkGate.Mode.QUIESCENT);
        var timer = mock(ScheduledExecutorService.class);
        var calls = new AtomicInteger();
        assertThatThrownBy(() -> new NasCopyCleanupDeadlineCloser(gate, timer, calls::incrementAndGet, System.nanoTime()))
            .hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
        verify(timer, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        assertThat(calls.get()).isZero();
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void lostOwnerBeforeCallbackPreventsCloseActionAndRemainsRecoveryRequired() {
        var owned = new AtomicBoolean(true);
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN, 1, state -> { }, () -> {
            if (!owned.get()) throw new IllegalStateException("isolated owner loss");
        });
        var timer = mock(ScheduledExecutorService.class);
        var callback = new AtomicReference<Runnable>();
        when(timer.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.NANOSECONDS)))
            .thenAnswer(call -> { callback.set(call.getArgument(0)); return mock(ScheduledFuture.class); });
        var calls = new AtomicInteger();
        try (var parent = gate.open(FileWorkGate.Kind.CLEANUP);
             var closer = new NasCopyCleanupDeadlineCloser(gate, timer, calls::incrementAndGet, System.nanoTime())) {
            owned.set(false);
            assertThatThrownBy(() -> callback.get().run()).hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
            assertThat(calls.get()).isZero();
        }
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void throwingCallbackStillAllowsLifecycleToClose() {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = mock(ScheduledExecutorService.class);
        var callback = new AtomicReference<Runnable>();
        when(timer.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.NANOSECONDS)))
            .thenAnswer(call -> { callback.set(call.getArgument(0)); return mock(ScheduledFuture.class); });
        try (var parent = gate.open(FileWorkGate.Kind.CLEANUP);
             var closer = new NasCopyCleanupDeadlineCloser(gate, timer, () -> { throw new IllegalStateException("close failed"); }, System.nanoTime())) {
            assertThatThrownBy(() -> callback.get().run()).isInstanceOf(IllegalStateException.class);
        }
        assertThat(gate.snapshot().activeWork()).isZero();
    }
}
