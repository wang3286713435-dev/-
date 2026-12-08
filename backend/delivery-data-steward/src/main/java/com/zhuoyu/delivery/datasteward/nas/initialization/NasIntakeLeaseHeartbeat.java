package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Cancellation stops future ticks; the child permit lasts until the actual callback exits. */
final class NasIntakeLeaseHeartbeat implements AutoCloseable {
    private final Object lifecycle = new Object();
    private final FileWorkGate gate;
    private final FileWorkGate.Permit permit;
    private final Runnable action;
    private final ScheduledFuture<?> task;
    static final String RENEWAL_TIMEOUT = "NAS_INTAKE_LEASE_RENEWAL_TIMEOUT";
    private static final String LEASE_LOST = "NAS_INITIALIZATION_LEASE_LOST";
    private final AtomicReference<String> stopCode = new AtomicReference<>();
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
            if (closed || stopCode.get() != null) return;
            inFlight++;
        }
        try (var binding = gate.bind(permit)) { action.run(); }
        catch (RuntimeException failed) {
            stopCode.set(failed instanceof BusinessException business && RENEWAL_TIMEOUT.equals(business.getCode())
                ? RENEWAL_TIMEOUT : LEASE_LOST);
        }
        catch (Error failed) { stopCode.set(LEASE_LOST); throw failed; }
        finally {
            synchronized (lifecycle) { inFlight--; lifecycle.notifyAll(); }
        }
    }

    void requireLive() {
        if (Thread.currentThread().isInterrupted()) throw NasInitializationRepository.conflict(LEASE_LOST);
        String code = stopCode.get();
        if (code != null) throw NasInitializationRepository.conflict(code);
    }

    <T> T prepareForPublication(Callable<T> preparation) throws Exception {
        T result;
        try (var heartbeat = this) {
            heartbeat.requireLive();
            result = preparation.call();
        }
        // close() joins any in-flight renewal. An unconfirmed result never reaches the publisher.
        requireLive();
        return result;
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
