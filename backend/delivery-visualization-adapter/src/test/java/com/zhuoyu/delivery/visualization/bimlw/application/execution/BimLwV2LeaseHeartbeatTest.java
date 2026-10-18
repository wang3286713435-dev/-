package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BimLwV2LeaseHeartbeatTest {

    private static final BimLwV2AttemptClaim CLAIM =
        new BimLwV2AttemptClaim(701L, 501L, 3L, "f".repeat(64));

    @Test
    void renewsSynchronouslyThenSchedulesAtNoMoreThanOneThirdLease() {
        List<String> order = new ArrayList<>();
        RecordingScheduler scheduler = new RecordingScheduler(order);
        BimLwV2AttemptLifecyclePort lifecycle = new LifecycleStub() {
            @Override
            public void renewLease(
                BimLwV2AttemptClaim claim,
                String leaseOwner,
                long leaseSeconds
            ) {
                order.add("renew");
                assertThat(claim).isEqualTo(CLAIM);
                assertThat(leaseOwner).isEqualTo("worker-a");
                assertThat(leaseSeconds).isEqualTo(90L);
            }
        };

        BimLwV2LeaseHeartbeat.Handle heartbeat =
            BimLwV2LeaseHeartbeat.factory(lifecycle, scheduler)
                .start(CLAIM, "worker-a", 90L);

        assertThat(order).containsExactly("renew", "schedule");
        assertThat(scheduler.initialDelay).isPositive();
        assertThat(scheduler.delay).isLessThanOrEqualTo(Duration.ofSeconds(30));
        heartbeat.close();
        assertThat(scheduler.task.cancelCount).hasValue(1);
    }

    @Test
    void latchesRenewalLossCancelsFutureRunsAndTripsTheProbe() {
        AtomicInteger renewals = new AtomicInteger();
        RecordingScheduler scheduler = new RecordingScheduler(new ArrayList<>());
        BimLwV2AttemptLifecyclePort lifecycle = new LifecycleStub() {
            @Override
            public void renewLease(
                BimLwV2AttemptClaim claim,
                String leaseOwner,
                long leaseSeconds
            ) {
                if (renewals.incrementAndGet() == 2) {
                    throw new IllegalStateException(
                        "database secret /private/worker/path"
                    );
                }
            }
        };
        BimLwV2LeaseHeartbeat.Handle heartbeat =
            BimLwV2LeaseHeartbeat.factory(lifecycle, scheduler)
                .start(CLAIM, "worker-a", 90L);

        scheduler.runnable.run();

        assertThat(scheduler.task.cancelCount).hasValue(1);
        assertThatThrownBy(heartbeat::assertOwned)
            .isInstanceOf(BimLwV2AttemptOwnershipLostException.class)
            .hasMessageNotContaining("secret")
            .hasMessageNotContaining("/private");
        scheduler.runnable.run();
        assertThat(renewals).hasValue(2);
        heartbeat.close();
        assertThat(scheduler.task.cancelCount).hasValue(1);
    }

    @Test
    void cancellationFailureNeverMasksTheAuthoritativeExecutionResult() {
        RecordingScheduler scheduler = new RecordingScheduler(new ArrayList<>());
        scheduler.task.cancelFailure = new IllegalStateException(
            "scheduler shutdown failed"
        );
        BimLwV2LeaseHeartbeat.Handle heartbeat =
            BimLwV2LeaseHeartbeat.factory(new LifecycleStub(), scheduler)
                .start(CLAIM, "worker-a", 90L);

        heartbeat.close();

        assertThat(scheduler.task.cancelCount).hasValue(1);
    }

    private static class LifecycleStub
        implements BimLwV2AttemptLifecyclePort {

        @Override
        public void renewLease(
            BimLwV2AttemptClaim claim,
            String leaseOwner,
            long leaseSeconds
        ) {}

        @Override
        public void failOwnedAttempt(
            BimLwV2AttemptClaim claim,
            String leaseOwner,
            FailureDisposition disposition,
            String failureCode,
            String safeMessage
        ) {
            throw new AssertionError("unexpected failure transition");
        }

        @Override
        public void markOutcomeUnknown(BimLwV2AttemptClaim claim) {
            throw new AssertionError("unexpected unknown transition");
        }
    }

    private static final class RecordingScheduler
        implements BimLwV2LeaseHeartbeat.FixedDelayScheduler {

        private final List<String> order;
        private final RecordingTask task = new RecordingTask();
        private Runnable runnable;
        private Duration initialDelay;
        private Duration delay;

        private RecordingScheduler(List<String> order) {
            this.order = order;
        }

        @Override
        public BimLwV2LeaseHeartbeat.ScheduledTask scheduleWithFixedDelay(
            Runnable task,
            Duration initialDelay,
            Duration delay
        ) {
            order.add("schedule");
            this.runnable = task;
            this.initialDelay = initialDelay;
            this.delay = delay;
            return this.task;
        }
    }

    private static final class RecordingTask
        implements BimLwV2LeaseHeartbeat.ScheduledTask {

        private final AtomicInteger cancelCount = new AtomicInteger();
        private RuntimeException cancelFailure;

        @Override
        public void cancel() {
            cancelCount.compareAndSet(0, 1);
            if (cancelFailure != null) {
                throw cancelFailure;
            }
        }
    }
}
