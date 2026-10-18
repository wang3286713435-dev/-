package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Maintains one fenced attempt lease without owning any scheduling policy or
 * Spring lifecycle. A first renewal is synchronous; later renewals use a
 * caller-supplied fixed-delay scheduler.
 */
public final class BimLwV2LeaseHeartbeat {

    private BimLwV2LeaseHeartbeat() {}

    public static Factory factory(
        BimLwV2AttemptLifecyclePort lifecycle,
        FixedDelayScheduler scheduler
    ) {
        BimLwV2AttemptLifecyclePort safeLifecycle = Objects.requireNonNull(
            lifecycle,
            "lifecycle"
        );
        FixedDelayScheduler safeScheduler = Objects.requireNonNull(
            scheduler,
            "scheduler"
        );
        return (claim, leaseOwner, leaseSeconds) -> start(
            safeLifecycle,
            safeScheduler,
            claim,
            leaseOwner,
            leaseSeconds
        );
    }

    private static Handle start(
        BimLwV2AttemptLifecyclePort lifecycle,
        FixedDelayScheduler scheduler,
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        long leaseSeconds
    ) {
        BimLwV2AttemptClaim safeClaim = Objects.requireNonNull(claim, "claim");
        String safeOwner = requireText(leaseOwner, "leaseOwner");
        if (leaseSeconds < 1L || leaseSeconds > 3600L) {
            throw new IllegalArgumentException(
                "BIM-LW lease duration is invalid"
            );
        }
        try {
            lifecycle.renewLease(
                safeClaim,
                safeOwner,
                leaseSeconds
            );
        } catch (RuntimeException lostOnFirstRenewal) {
            throw new BimLwV2AttemptOwnershipLostException(
                lostOnFirstRenewal
            );
        }

        Duration delay = Duration.ofSeconds(leaseSeconds).dividedBy(3L);
        State state = new State(
            () -> lifecycle.renewLease(
                safeClaim,
                safeOwner,
                leaseSeconds
            )
        );
        try {
            ScheduledTask task = Objects.requireNonNull(
                scheduler.scheduleWithFixedDelay(
                    state::renew,
                    delay,
                    delay
                ),
                "scheduled heartbeat"
            );
            state.attach(task);
            return state;
        } catch (RuntimeException schedulingFailure) {
            state.close();
            throw new IllegalStateException(
                "BIM-LW heartbeat could not be scheduled",
                schedulingFailure
            );
        }
    }

    @FunctionalInterface
    public interface Factory {
        Handle start(
            BimLwV2AttemptClaim claim,
            String leaseOwner,
            long leaseSeconds
        );
    }

    public interface Handle
        extends BimLwV2AttemptOwnershipProbe, AutoCloseable {

        @Override
        void close();
    }

    @FunctionalInterface
    public interface FixedDelayScheduler {
        ScheduledTask scheduleWithFixedDelay(
            Runnable task,
            Duration initialDelay,
            Duration delay
        );
    }

    @FunctionalInterface
    public interface ScheduledTask {
        void cancel();
    }

    @FunctionalInterface
    private interface Renewal {
        void renew();
    }

    private static final class State implements Handle {

        private final Renewal renewal;
        private final AtomicReference<RuntimeException> loss =
            new AtomicReference<>();
        private final AtomicReference<ScheduledTask> scheduledTask =
            new AtomicReference<>();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicBoolean renewalInProgress = new AtomicBoolean();

        private State(Renewal renewal) {
            this.renewal = renewal;
        }

        private void attach(ScheduledTask task) {
            if (!scheduledTask.compareAndSet(null, task)) {
                throw new IllegalStateException(
                    "BIM-LW heartbeat task was already attached"
                );
            }
            if (closed.get() || loss.get() != null) {
                cancelOnce();
            }
        }

        private void renew() {
            if (closed.get() || loss.get() != null) {
                return;
            }
            if (!renewalInProgress.compareAndSet(false, true)) {
                return;
            }
            try {
                if (closed.get() || loss.get() != null) {
                    return;
                }
                renewal.renew();
            } catch (RuntimeException renewalFailure) {
                if (loss.compareAndSet(null, renewalFailure)) {
                    cancelOnce();
                }
            } finally {
                renewalInProgress.set(false);
            }
        }

        @Override
        public void assertOwned() {
            RuntimeException failure = loss.get();
            if (failure != null) {
                throw new BimLwV2AttemptOwnershipLostException(failure);
            }
            if (closed.get()) {
                throw new IllegalStateException("BIM-LW heartbeat is closed");
            }
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                cancelOnce();
            }
        }

        private void cancelOnce() {
            ScheduledTask task = scheduledTask.get();
            if (task != null && cancelled.compareAndSet(false, true)) {
                try {
                    task.cancel();
                } catch (RuntimeException ignored) {
                    // Closing a heartbeat must never replace the execution's
                    // authoritative success or failure.
                }
            }
        }
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
