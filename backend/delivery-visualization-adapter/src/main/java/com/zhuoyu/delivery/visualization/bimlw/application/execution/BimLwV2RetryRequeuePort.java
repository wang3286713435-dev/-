package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.time.Duration;
import java.util.Objects;

/** Requeues a bounded set of due retryable BIM-LW jobs. */
public interface BimLwV2RetryRequeuePort {

    int MAX_BATCH_SIZE = 100;
    int MAX_ATTEMPTS = 32;
    Duration MAX_BACKOFF = Duration.ofDays(7);

    RetryResult requeueDue(RetryRequest request);

    record RetryRequest(
        int maxJobs,
        int maxAttempts,
        Duration initialBackoff,
        Duration maxBackoff
    ) {

        public RetryRequest {
            if (maxJobs < 1 || maxJobs > MAX_BATCH_SIZE) {
                throw new IllegalArgumentException(
                    "BIM-LW retry batch is invalid"
                );
            }
            if (maxAttempts < 2 || maxAttempts > MAX_ATTEMPTS) {
                throw new IllegalArgumentException(
                    "BIM-LW retry attempt limit is invalid"
                );
            }
            initialBackoff = wholeSecondDuration(
                initialBackoff,
                "initial backoff"
            );
            maxBackoff = wholeSecondDuration(maxBackoff, "max backoff");
            if (
                maxBackoff.compareTo(initialBackoff) < 0
                || maxBackoff.compareTo(MAX_BACKOFF) > 0
            ) {
                throw new IllegalArgumentException(
                    "BIM-LW retry backoff bounds are invalid"
                );
            }
        }

        public Duration backoffForAttemptCount(int attemptsUsed) {
            if (attemptsUsed < 1) {
                throw new IllegalArgumentException(
                    "BIM-LW retry attempt count is invalid"
                );
            }
            long maximumSeconds = maxBackoff.toSeconds();
            long seconds = initialBackoff.toSeconds();
            for (
                int attempt = 1;
                attempt < attemptsUsed && seconds < maximumSeconds;
                attempt++
            ) {
                seconds = seconds > maximumSeconds / 2L
                    ? maximumSeconds
                    : Math.min(maximumSeconds, seconds * 2L);
            }
            return Duration.ofSeconds(seconds);
        }

        private static Duration wholeSecondDuration(
            Duration duration,
            String name
        ) {
            Duration safe = Objects.requireNonNull(duration, name);
            if (safe.isZero() || safe.isNegative() || safe.getNano() != 0) {
                throw new IllegalArgumentException(
                    "BIM-LW retry " + name + " is invalid"
                );
            }
            return safe;
        }
    }

    record RetryResult(int examined, int requeued) {

        public RetryResult {
            if (examined < 0 || requeued < 0 || requeued > examined) {
                throw new IllegalArgumentException(
                    "BIM-LW retry result is invalid"
                );
            }
        }

        public static RetryResult empty() {
            return new RetryResult(0, 0);
        }
    }
}
