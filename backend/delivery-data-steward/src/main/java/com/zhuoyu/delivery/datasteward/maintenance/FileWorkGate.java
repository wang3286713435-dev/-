package com.zhuoyu.delivery.datasteward.maintenance;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class FileWorkGate {

    public enum Mode { OPEN, DRAINING, QUIESCENT, RECOVERY_REQUIRED }

    public enum Kind {
        HTTP_CONTENT, NAS_SCAN, OBJECTIFICATION, AUTOPILOT, INTEGRITY_REPAIR,
        ASSET_CHECKSUM, FILE_TASK, CLOUD_CACHE, SOURCE_ENRICHMENT, SOURCE_IO,
        STORE_WRITE, CLEANUP, ASYNC
    }

    public record Snapshot(Mode mode, long rowVersion, int activeWork,
                           Map<Kind, Integer> activeByKind) { }

    private final Map<Long, Kind> active = new HashMap<>();
    private final ThreadLocal<Permit> current = new ThreadLocal<>();
    private final Consumer<Snapshot> stateCommitter;
    private final Runnable ownershipCheck;
    private Mode mode;
    private long rowVersion;
    private long nextPermitId;

    public FileWorkGate(Mode initialMode) {
        this(initialMode, 0L, state -> { }, () -> { });
    }

    public FileWorkGate(Mode initialMode, long initialVersion, Consumer<Snapshot> stateCommitter,
                        Runnable ownershipCheck) {
        this.mode = java.util.Objects.requireNonNull(initialMode, "initialMode");
        if (initialVersion < 0) throw new IllegalArgumentException("Negative maintenance version");
        this.rowVersion = initialVersion;
        this.stateCommitter = java.util.Objects.requireNonNull(stateCommitter, "stateCommitter");
        this.ownershipCheck = java.util.Objects.requireNonNull(ownershipCheck, "ownershipCheck");
    }

    public synchronized Permit enter(Kind kind) {
        if (!verifyOwner()) throw unavailable();
        Permit parent = current.get();
        if (parent != null) {
            return fork(parent, kind);
        }
        if (mode != Mode.OPEN) {
            throw unavailable();
        }
        return register(kind);
    }

    public synchronized Binding bind(Permit permit) {
        if (!verifyOwner() || mode == Mode.RECOVERY_REQUIRED
            || permit == null || permit.owner() != this || permit.closeRequested
            || !active.containsKey(permit.id)) {
            throw unavailable();
        }
        Permit previous = current.get();
        current.set(permit);
        return new Binding(permit, previous);
    }

    public ExecutorService trackedExecutor(ExecutorService delegate, Kind kind) {
        return new TrackedExecutor(java.util.Objects.requireNonNull(delegate, "delegate"), kind);
    }

    public Work open(Kind kind) {
        Permit permit = enter(kind);
        try { return new Work(permit, bind(permit)); }
        catch (RuntimeException failure) { permit.close(); throw failure; }
    }

    public void execute(java.util.concurrent.Executor executor, Kind kind, Runnable command) {
        TrackedTask task = new TrackedTask(command, enter(kind));
        try { executor.execute(task); }
        catch (RuntimeException failure) { task.abandon(); throw failure; }
    }

    public java.io.InputStream openStream(StreamOpener opener) throws Exception {
        Permit permit = enter(Kind.SOURCE_IO);
        try (Binding ignored = bind(permit)) {
            java.io.InputStream stream = opener.open();
            java.io.InputStream tracked = new java.io.FilterInputStream(stream) {
                private final java.util.concurrent.atomic.AtomicBoolean closed =
                    new java.util.concurrent.atomic.AtomicBoolean();
                @Override public void close() throws java.io.IOException {
                    if (closed.compareAndSet(false, true)) {
                        try { super.close(); }
                        catch (java.io.IOException | RuntimeException | Error failure) {
                            synchronized (FileWorkGate.this) { recover(); }
                            throw failure;
                        } finally { permit.close(); }
                    }
                }
            };
            synchronized (this) { permit.rollbackResource = tracked; }
            return tracked;
        } catch (Exception | Error failure) { permit.close(); throw failure; }
    }

    @FunctionalInterface
    public interface StreamOpener { java.io.InputStream open() throws Exception; }

    public final class Work implements AutoCloseable {
        private final Permit permit;
        private final Binding binding;
        private Work(Permit permit, Binding binding) { this.permit = permit; this.binding = binding; }
        @Override public void close() { try { binding.close(); } finally { permit.close(); } }
    }

    public synchronized Permit fork(Permit parent, Kind kind) {
        if (!verifyOwner() || parent == null || parent.owner() != this || parent.closeRequested
            || !active.containsKey(parent.id)
            || mode == Mode.RECOVERY_REQUIRED) {
            throw unavailable();
        }
        return register(kind);
    }

    private Permit register(Kind kind) {
        long id = ++nextPermitId;
        active.put(id, java.util.Objects.requireNonNull(kind, "kind"));
        Permit permit = new Permit(id);
        try {
            permit.attachTransaction();
            return permit;
        } catch (RuntimeException failure) {
            active.remove(id);
            throw failure;
        }
    }

    public synchronized Snapshot drain() {
        if (verifyOwner() && mode == Mode.OPEN) {
            transition(active.isEmpty() ? Mode.QUIESCENT : Mode.DRAINING);
        }
        return snapshot();
    }

    public synchronized Snapshot resume(long expectedVersion) {
        if (!verifyOwner()) return snapshot();
        if (rowVersion != expectedVersion || mode != Mode.QUIESCENT || !active.isEmpty()) {
            throw new BusinessException("FILE_MAINTENANCE_CONTROL_CONFLICT",
                "维护状态已变化，请刷新后重试。", HttpStatus.CONFLICT);
        }
        transition(Mode.OPEN);
        return snapshot();
    }

    public synchronized Snapshot snapshot() {
        verifyOwner();
        return snapshotOf(mode, rowVersion);
    }

    private Snapshot snapshotOf(Mode targetMode, long version) {
        Map<Kind, Integer> counts = new EnumMap<>(Kind.class);
        active.values().forEach(kind -> counts.merge(kind, 1, Integer::sum));
        return new Snapshot(targetMode, version, active.size(), Map.copyOf(counts));
    }

    private synchronized void release(long id) {
        if (active.remove(id) != null && active.isEmpty() && mode == Mode.DRAINING) {
            transition(Mode.QUIESCENT);
        }
    }

    private void transition(Mode next) {
        if (!verifyOwner()) return;
        Snapshot target = snapshotOf(next, rowVersion + 1L);
        try {
            // Only local state persistence belongs here; DB audit must not hold this monitor.
            stateCommitter.accept(target);
            mode = next;
            rowVersion = target.rowVersion();
        } catch (RuntimeException failure) {
            recover();
        }
    }

    private boolean verifyOwner() {
        try {
            ownershipCheck.run();
            return true;
        } catch (RuntimeException failure) {
            recover();
            return false;
        }
    }

    private void recover() {
        if (mode != Mode.RECOVERY_REQUIRED) {
            mode = Mode.RECOVERY_REQUIRED;
            rowVersion++;
        }
    }

    private static BusinessException unavailable() {
        return new BusinessException("PLATFORM_FILE_MAINTENANCE",
            "平台文件服务正在维护，请稍后重试。", HttpStatus.SERVICE_UNAVAILABLE);
    }

    public final class Binding implements AutoCloseable {
        private final Permit permit;
        private final Permit previous;
        private final Thread thread = Thread.currentThread();
        private boolean closed;

        private Binding(Permit permit, Permit previous) {
            this.permit = permit;
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            if (Thread.currentThread() != thread || current.get() != permit) {
                throw new IllegalStateException("Work binding must close on its owner thread in order");
            }
            closed = true;
            if (previous == null) current.remove();
            else current.set(previous);
        }
    }

    private final class TrackedExecutor extends AbstractExecutorService {
        private final ExecutorService delegate;
        private final Kind kind;

        private TrackedExecutor(ExecutorService delegate, Kind kind) {
            this.delegate = delegate;
            this.kind = java.util.Objects.requireNonNull(kind, "kind");
        }

        @Override
        public void execute(Runnable command) {
            java.util.Objects.requireNonNull(command, "command");
            TrackedTask task = new TrackedTask(command, enter(kind));
            try { delegate.execute(task); }
            catch (RuntimeException failure) { task.abandon(); throw failure; }
        }

        @Override public void shutdown() { delegate.shutdown(); }
        @Override public boolean isShutdown() { return delegate.isShutdown(); }
        @Override public boolean isTerminated() { return delegate.isTerminated(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }

        @Override
        public List<Runnable> shutdownNow() {
            List<Runnable> abandoned = new ArrayList<>();
            for (Runnable task : delegate.shutdownNow()) {
                if (task instanceof TrackedTask tracked) {
                    tracked.abandon();
                    abandoned.add(tracked.command);
                } else abandoned.add(task);
            }
            return abandoned;
        }
    }

    private final class TrackedTask implements Runnable {
        private final Runnable command;
        private final Permit permit;
        private final AtomicInteger phase = new AtomicInteger();

        private TrackedTask(Runnable command, Permit permit) {
            this.command = command;
            this.permit = permit;
        }

        @Override
        public void run() {
            if (!phase.compareAndSet(0, 1)) return;
            try (Binding ignored = bind(permit)) { command.run(); }
            finally { phase.set(2); permit.close(); }
        }

        private void abandon() {
            if (phase.compareAndSet(0, 2)) {
                if (command instanceof Future<?> future) future.cancel(false);
                permit.close();
            }
        }
    }

    public final class Permit implements AutoCloseable {
        private final long id;
        private boolean closeRequested;
        private int transactionHolds;
        private java.io.InputStream rollbackResource;

        private Permit(long id) {
            this.id = id;
        }

        private FileWorkGate owner() {
            return FileWorkGate.this;
        }

        private void attachTransaction() {
            if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
                for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                    if (synchronization instanceof TransactionBarrier barrier
                        && barrier.owner() == FileWorkGate.this) {
                        barrier.attach(this);
                        return;
                    }
                }
                TransactionBarrier barrier = new TransactionBarrier();
                TransactionSynchronizationManager.registerSynchronization(barrier);
                barrier.attach(this);
            }
        }

        @Override
        public void close() {
            synchronized (FileWorkGate.this) {
                if (closeRequested) {
                    return;
                }
                attachTransaction();
                closeRequested = true;
                if (transactionHolds == 0) {
                    release(id);
                }
            }
        }
    }

    private final class TransactionBarrier implements TransactionSynchronization {
        private final Set<Permit> participants = new HashSet<>();
        private boolean completed;

        private FileWorkGate owner() {
            return FileWorkGate.this;
        }

        private void attach(Permit permit) {
            if (!completed && participants.add(permit)) {
                permit.transactionHolds++;
            }
        }

        @Override
        public void afterCompletion(int status) {
            List<java.io.InputStream> abandoned = new ArrayList<>();
            synchronized (FileWorkGate.this) {
                if (completed) return;
                completed = true;
                if (status != TransactionSynchronization.STATUS_COMMITTED) {
                    for (Permit permit : participants) {
                        if (!permit.closeRequested && permit.rollbackResource != null) {
                            abandoned.add(permit.rollbackResource);
                        }
                    }
                    if (status == TransactionSynchronization.STATUS_UNKNOWN) recover();
                }
            }
            // I/O must not run under the admission monitor: close callbacks can wait on other work.
            for (java.io.InputStream stream : abandoned) {
                try { stream.close(); }
                catch (Exception failure) { synchronized (FileWorkGate.this) { recover(); } }
            }
            synchronized (FileWorkGate.this) {
                for (Permit permit : participants) {
                    permit.rollbackResource = null;
                    permit.transactionHolds--;
                    if (permit.closeRequested && permit.transactionHolds == 0) {
                        release(permit.id);
                    }
                }
                participants.clear();
            }
        }
    }
}
