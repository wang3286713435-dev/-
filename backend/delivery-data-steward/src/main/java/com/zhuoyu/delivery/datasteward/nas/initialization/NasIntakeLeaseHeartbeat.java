package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Cancellation stops future ticks; the child permit lasts until the actual callback exits. */
final class NasIntakeLeaseHeartbeat implements AutoCloseable {
    private final Object lifecycle = new Object();
    private final FileWorkGate gate;
    private final FileWorkGate.Permit permit;
    private final Runnable action;
    private final ScheduledFuture<?> task;
    private final AtomicBoolean live = new AtomicBoolean(true);
    private boolean closed;
    private int inFlight;

    NasIntakeLeaseHeartbeat(FileWorkGate gate, ScheduledExecutorService timer, Runnable action, Duration period) {
        this.gate = Objects.requireNonNull(gate);
        this.action = Objects.requireNonNull(action);
        Objects.requireNonNull(timer);
        long nanos = Objects.requireNonNull(period).toNanos();
        if (nanos <= 0) throw new IllegalArgumentException("Positive heartbeat period required");
        // Called on the admitted quantum thread, so this is a child even during DRAINING.
        this.permit = gate.enter(FileWorkGate.Kind.ASYNC);
        try { task = timer.scheduleAtFixedRate(this::tick, nanos, nanos, TimeUnit.NANOSECONDS); }
        catch (RuntimeException | Error rejected) { permit.close(); throw rejected; }
    }

    private void tick() {
        synchronized (lifecycle) {
            if (closed || !live.get()) return;
            inFlight++;
        }
        try (var binding = gate.bind(permit)) { action.run(); }
        catch (RuntimeException failed) { live.set(false); }
        catch (Error failed) { live.set(false); throw failed; }
        finally {
            synchronized (lifecycle) { inFlight--; lifecycle.notifyAll(); }
        }
    }

    void requireLive() {
        if (!live.get() || Thread.currentThread().isInterrupted())
            throw NasInitializationRepository.conflict("NAS_INITIALIZATION_LEASE_LOST");
    }

    @Override public void close() {
        synchronized (lifecycle) { closed = true; }
        RuntimeException cancellationFailure = null;
        try { task.cancel(false); }
        catch (RuntimeException failed) { cancellationFailure = failed; }
        boolean interrupted = false;
        synchronized (lifecycle) {
            while (inFlight != 0) {
                try { lifecycle.wait(); }
                catch (InterruptedException stopped) { interrupted = true; }
            }
        }
        try { permit.close(); }
        finally { if (interrupted) Thread.currentThread().interrupt(); }
        if (cancellationFailure != null) throw cancellationFailure;
    }
}
