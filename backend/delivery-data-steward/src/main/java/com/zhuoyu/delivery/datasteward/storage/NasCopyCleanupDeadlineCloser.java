package com.zhuoyu.delivery.datasteward.storage;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** One response deadline; cancellation never stands in for actual callback completion. */
final class NasCopyCleanupDeadlineCloser implements AutoCloseable {
    private final Object lifecycle = new Object();
    private final FileWorkGate gate;
    private final FileWorkGate.Permit permit;
    private final ScheduledExecutorService timer;
    private final ScheduledFuture<?> task;
    private final Runnable action;
    private boolean closed;
    private int inFlight;

    static NasCopyCleanupDeadlineCloser schedule(FileWorkGate gate, Runnable action, long deadline) {
        var timer = Executors.newSingleThreadScheduledExecutor(command -> {
            var thread = new Thread(command, "nas-copy-sha-deadline");
            thread.setDaemon(true);
            return thread;
        });
        return new NasCopyCleanupDeadlineCloser(gate, timer, action, deadline);
    }

    NasCopyCleanupDeadlineCloser(FileWorkGate gate, ScheduledExecutorService timer, Runnable action, long deadline) {
        this.gate = Objects.requireNonNull(gate);
        this.timer = Objects.requireNonNull(timer);
        this.action = Objects.requireNonNull(action);
        FileWorkGate.Permit reserved = null;
        try {
            reserved = gate.enter(FileWorkGate.Kind.ASYNC);
            this.permit = reserved;
            this.task = timer.schedule(this::fire, Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (RuntimeException | Error rejected) {
            try { if (reserved != null) reserved.close(); }
            finally { timer.shutdown(); }
            throw rejected;
        }
    }

    private void fire() {
        synchronized (lifecycle) {
            if (closed) return;
            inFlight++;
        }
        try (var binding = gate.bind(permit)) { action.run(); }
        finally {
            synchronized (lifecycle) { inFlight--; lifecycle.notifyAll(); }
        }
    }

    @Override public void close() {
        synchronized (lifecycle) { closed = true; }
        RuntimeException failure = null;
        try { task.cancel(false); }
        catch (RuntimeException rejected) { failure = rejected; }
        try { timer.shutdown(); }
        catch (RuntimeException rejected) {
            if (failure == null) failure = rejected;
            else failure.addSuppressed(rejected);
        }
        boolean interrupted = false;
        synchronized (lifecycle) {
            while (inFlight != 0) {
                try { lifecycle.wait(); }
                catch (InterruptedException stopped) { interrupted = true; }
            }
        }
        try { permit.close(); }
        finally { if (interrupted) Thread.currentThread().interrupt(); }
        if (failure != null) throw failure;
    }
}
