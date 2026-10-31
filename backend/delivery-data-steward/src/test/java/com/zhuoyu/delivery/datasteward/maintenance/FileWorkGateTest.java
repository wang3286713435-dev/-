package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class FileWorkGateTest {

    @Test
    void drainRejectsNewWorkAndWaitsForTheExistingPermitToReallyClose() {
        FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var work = gate.enter(FileWorkGate.Kind.NAS_SCAN);

        gate.drain();

        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
        assertThat(gate.snapshot().activeWork()).isEqualTo(1);
        assertThatThrownBy(() -> gate.enter(FileWorkGate.Kind.CLOUD_CACHE))
            .isInstanceOfSatisfying(BusinessException.class, failure ->
                assertThat(failure.getCode()).isEqualTo("PLATFORM_FILE_MAINTENANCE"));

        work.close();
        work.close();

        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test
    void anAdmittedParentCanFinishItsChildButCannotDelegateAfterClosing() {
        FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var parent = gate.enter(FileWorkGate.Kind.INTEGRITY_REPAIR);
        gate.drain();
        var child = gate.fork(parent, FileWorkGate.Kind.STORE_WRITE);

        parent.close();
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
        assertThat(gate.snapshot().activeWork()).isEqualTo(1);
        assertThatThrownBy(() -> gate.fork(parent, FileWorkGate.Kind.STORE_WRITE))
            .isInstanceOf(BusinessException.class);

        child.close();
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }

    @Test
    void returningFromWorkDoesNotHideAnUncommittedTransaction() {
        FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            var work = gate.enter(FileWorkGate.Kind.SOURCE_ENRICHMENT);
            gate.drain();
            work.close();

            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            TransactionSynchronizationManager.getSynchronizations().forEach(callback ->
                callback.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));

            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void cancellingAFutureDoesNotHideAChildThatHasNotActuallyStopped() throws Exception {
        FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var pool = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var parent = gate.enter(FileWorkGate.Kind.CLOUD_CACHE);
        try {
            java.util.concurrent.Future<?> future;
            try (var binding = gate.bind(parent)) {
                future = gate.trackedExecutor(pool, FileWorkGate.Kind.STORE_WRITE).submit(() -> {
                    started.countDown();
                    boolean interrupted = false;
                    for (;;) {
                        try { finish.await(); break; }
                        catch (InterruptedException ignored) { interrupted = true; }
                    }
                    if (interrupted) Thread.currentThread().interrupt();
                });
            }
            assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
            gate.drain();
            parent.close();
            future.cancel(true);

            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            finish.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        } finally {
            finish.countDown();
            pool.shutdownNow();
            parent.close();
        }
    }

    @Test
    void childWorkMustAlsoWaitForItsOwnTransactionAfterTheParentTransactionEnds() {
        FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            var parent = gate.enter(FileWorkGate.Kind.INTEGRITY_REPAIR);
            var child = gate.fork(parent, FileWorkGate.Kind.STORE_WRITE);
            gate.drain();
            parent.close();
            TransactionSynchronizationManager.getSynchronizations().forEach(callback ->
                callback.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.initSynchronization();

            child.close();

            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            TransactionSynchronizationManager.getSynchronizations().forEach(callback ->
                callback.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void aFailedStateCommitNeverOpensAdmission() {
        FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.QUIESCENT, 4L,
            state -> { throw new IllegalStateException("isolated state failure"); }, () -> { });

        gate.resume(4L);

        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        assertThatThrownBy(() -> gate.enter(FileWorkGate.Kind.HTTP_CONTENT))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void queuedWorkCannotStartAfterOwnershipIsLost() {
        var owned = new java.util.concurrent.atomic.AtomicBoolean(true);
        FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN, 0L, state -> { },
            () -> { if (!owned.get()) throw new IllegalStateException("lost"); });
        var permit = gate.enter(FileWorkGate.Kind.ASYNC);
        owned.set(false);

        assertThatThrownBy(() -> gate.bind(permit)).isInstanceOf(BusinessException.class);
        permit.close();
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
    }

    @Test
    void rejectingAnEnqueuedChildDoesNotLeakItsPermit() {
        FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var pool = Executors.newSingleThreadExecutor();
        pool.shutdown();
        assertThatThrownBy(() -> gate.trackedExecutor(pool, FileWorkGate.Kind.ASYNC)
            .submit(() -> { })).isInstanceOf(java.util.concurrent.RejectedExecutionException.class);
        assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }

    @Test
    void aFailedStreamCloseCannotBeReportedAsSuccessfullyQuiescent() throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var stream = gate.openStream(() -> new java.io.ByteArrayInputStream(new byte[]{1}) {
            @Override public void close() throws java.io.IOException {
                throw new java.io.IOException("isolated close failure");
            }
        });
        gate.drain();

        assertThatThrownBy(stream::close).isInstanceOf(java.io.IOException.class);
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
    }

    @Test
    void aPersistenceFailureCannotLetPreviouslyQueuedWorkBegin() {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN, 0L,
            state -> { throw new IllegalStateException("isolated persistence failure"); }, () -> { });
        var queued = gate.enter(FileWorkGate.Kind.ASYNC);
        gate.drain();
        try {
            assertThatThrownBy(() -> gate.bind(queued)).isInstanceOf(BusinessException.class);
        } finally { queued.close(); }
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
    }
}
