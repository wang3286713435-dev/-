package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class NasIntakeLeaseHeartbeatTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"NAS_INTAKE_LEASE_RENEWAL_TIMEOUT", "NAS_INITIALIZATION_LEASE_LOST"})
    void failedRenewalDuringPreparationDiscardsTheResultAndStopsFutureTicks(String failureCode) {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = mock(ScheduledExecutorService.class);
        var callback = new AtomicReference<Runnable>();
        var future = mock(ScheduledFuture.class);
        when(timer.scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class)))
            .thenAnswer(call -> { callback.set(call.getArgument(0)); return future; });
        var renewal = mock(Runnable.class);
        doThrow(NasInitializationRepository.conflict(failureCode)).when(renewal).run();
        try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN)) {
            var heartbeat = new NasIntakeLeaseHeartbeat(gate, timer, renewal, Duration.ofSeconds(20));
            assertThatThrownBy(() -> heartbeat.prepareForPublication(() -> {
                callback.get().run();
                return "already-prepared-result";
            })).hasFieldOrPropertyWithValue("code", failureCode);
            callback.get().run();
            verify(renewal, times(1)).run();
            verify(future).cancel(false);
        }
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void rejectedScheduleDoesNotLeakTheReservedChild() {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = mock(ScheduledExecutorService.class);
        when(timer.scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class)))
            .thenThrow(new RejectedExecutionException("isolated rejection"));
        try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN)) {
            assertThatThrownBy(() -> new NasIntakeLeaseHeartbeat(gate, timer, () -> { }, Duration.ofMillis(1)))
                .isInstanceOf(RejectedExecutionException.class);
            assertThat(gate.snapshot().activeWork()).isEqualTo(1);
        }
        assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }

    @Test void renewalFinishingAfterBytesArePreparedCanStillPreventPublication() throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = mock(ScheduledExecutorService.class);
        var callback = new AtomicReference<Runnable>();
        var future = mock(ScheduledFuture.class);
        var renewalStarted = new CountDownLatch(1);
        var endingPreparation = new CountDownLatch(1);
        var releaseRenewal = new CountDownLatch(1);
        when(timer.scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class)))
            .thenAnswer(call -> { callback.set(call.getArgument(0)); return future; });
        when(future.cancel(false)).thenAnswer(call -> { endingPreparation.countDown(); return true; });
        var threads = Executors.newFixedThreadPool(2);
        try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN)) {
            var heartbeat = new NasIntakeLeaseHeartbeat(gate, timer, () -> {
                renewalStarted.countDown();
                await(releaseRenewal);
                throw NasInitializationRepository.conflict(NasIntakeLeaseHeartbeat.RENEWAL_TIMEOUT);
            }, Duration.ofSeconds(20));
            var tick = threads.submit(callback.get());
            assertThat(renewalStarted.await(3, TimeUnit.SECONDS)).isTrue();
            var result = threads.submit(() -> heartbeat.prepareForPublication(() -> "prepared"));
            assertThat(endingPreparation.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(result.isDone()).isFalse();
            releaseRenewal.countDown();
            tick.get(3, TimeUnit.SECONDS);
            assertThatThrownBy(() -> result.get(3, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause().hasFieldOrPropertyWithValue("code", NasIntakeLeaseHeartbeat.RENEWAL_TIMEOUT);
        } finally {
            releaseRenewal.countDown();
            threads.shutdownNow();
            assertThat(threads.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void ownershipLossStopsTheCallbackRatherThanTreatingItAsOrdinaryDrain() {
        var owned = new java.util.concurrent.atomic.AtomicBoolean(true);
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN, 1, state -> { }, () -> {
            if (!owned.get()) throw new IllegalStateException("isolated ownership loss");
        });
        var timer = mock(ScheduledExecutorService.class);
        var future = mock(ScheduledFuture.class);
        var callback = new AtomicReference<Runnable>();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        when(timer.scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class)))
            .thenAnswer(call -> { callback.set(call.getArgument(0)); return future; });
        try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN);
             var heartbeat = new NasIntakeLeaseHeartbeat(gate, timer, calls::incrementAndGet, Duration.ofMillis(1))) {
            owned.set(false); callback.get().run();
            assertThat(calls.get()).isZero();
            assertThatThrownBy(heartbeat::requireLive)
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEASE_LOST");
        }
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void realTimerBindsItsReservedChildAndFinishesNestedWorkWhileDraining() throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = Executors.newSingleThreadScheduledExecutor();
        var ready = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var parent = gate.open(FileWorkGate.Kind.NAS_SCAN);
        NasIntakeLeaseHeartbeat heartbeat = null;
        try {
            heartbeat = new NasIntakeLeaseHeartbeat(gate, timer, () -> {
                ready.countDown(); await(proceed);
                try (var nested = gate.open(FileWorkGate.Kind.STORE_WRITE)) {
                    assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
                    finished.countDown();
                }
            }, Duration.ofMillis(1));
            assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
            gate.drain(); parent.close(); proceed.countDown();
            assertThat(finished.await(3, TimeUnit.SECONDS)).isTrue();
            heartbeat.close();
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
            assertThat(gate.snapshot().activeWork()).isZero();
        } finally {
            proceed.countDown();
            if (heartbeat != null) heartbeat.close();
            parent.close(); timer.shutdownNow();
            assertThat(timer.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
        }
    }
    @Test void cancellingDoneFutureCannotHideAnActuallyRunningHeartbeatTransaction() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:intake_heartbeat_" + java.util.UUID.randomUUID()
            + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE heartbeat_test(id BIGINT PRIMARY KEY)");
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var timer = mock(ScheduledExecutorService.class);
        var future = mock(ScheduledFuture.class);
        var callback = new AtomicReference<Runnable>();
        var inSql = new CountDownLatch(1);
        var releaseSql = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        when(timer.scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class)))
            .thenAnswer(call -> { callback.set(call.getArgument(0)); return future; });
        when(future.cancel(false)).thenAnswer(call -> { cancelled.countDown(); return true; });
        when(future.isDone()).thenReturn(true);
        var threads = Executors.newFixedThreadPool(2);
        var parent = gate.open(FileWorkGate.Kind.NAS_SCAN);
        NasIntakeLeaseHeartbeat heartbeat = null;
        try {
            heartbeat = new NasIntakeLeaseHeartbeat(gate, timer, () -> transaction.executeWithoutResult(status -> {
                jdbc.update("INSERT INTO heartbeat_test(id) VALUES(1)");
                inSql.countDown();
                await(releaseSql);
            }), Duration.ofMillis(1));
            var running = threads.submit(callback.get());
            assertThat(inSql.await(3, TimeUnit.SECONDS)).isTrue();
            gate.drain(); parent.close();
            var ownedHeartbeat = heartbeat;
            var closing = threads.submit(ownedHeartbeat::close);
            assertThat(cancelled.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            assertThat(closing.isDone()).isFalse();
            releaseSql.countDown();
            running.get(3, TimeUnit.SECONDS); closing.get(3, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM heartbeat_test", Integer.class)).isEqualTo(1);
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
            assertThat(gate.snapshot().activeWork()).isZero();
            callback.get().run();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM heartbeat_test", Integer.class)).isEqualTo(1);
        } finally {
            releaseSql.countDown();
            if (heartbeat != null) heartbeat.close();
            parent.close(); threads.shutdownNow();
            assertThat(threads.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void await(CountDownLatch latch) {
        try { if (!latch.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("ISOLATED_TEST_TIMEOUT"); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new IllegalStateException(stopped); }
    }
}
