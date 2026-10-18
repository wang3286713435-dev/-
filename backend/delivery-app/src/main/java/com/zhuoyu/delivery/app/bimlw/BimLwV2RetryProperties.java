package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryRequest;
import java.time.Duration;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "delivery.bim-lw.retry")
public final class BimLwV2RetryProperties implements InitializingBean {

    private int maxJobs = 8;
    private int maxAttempts = 3;
    private Duration initialBackoff = Duration.ofMinutes(1);
    private Duration maxBackoff = Duration.ofHours(1);
    private Duration initialDelay = Duration.ofSeconds(30);
    private Duration pollDelay = Duration.ofSeconds(30);

    public int getMaxJobs() {
        return maxJobs;
    }

    public void setMaxJobs(int maxJobs) {
        this.maxJobs = maxJobs;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public Duration getInitialBackoff() {
        return initialBackoff;
    }

    public void setInitialBackoff(Duration initialBackoff) {
        this.initialBackoff = initialBackoff;
    }

    public Duration getMaxBackoff() {
        return maxBackoff;
    }

    public void setMaxBackoff(Duration maxBackoff) {
        this.maxBackoff = maxBackoff;
    }

    public Duration getInitialDelay() {
        return initialDelay;
    }

    public void setInitialDelay(Duration initialDelay) {
        this.initialDelay = initialDelay;
    }

    public Duration getPollDelay() {
        return pollDelay;
    }

    public void setPollDelay(Duration pollDelay) {
        this.pollDelay = pollDelay;
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    public void validate() {
        if (maxJobs < 1 || maxJobs > 100) {
            throw new IllegalStateException(
                "delivery.bim-lw.retry.max-jobs must be between 1 and 100"
            );
        }
        if (maxAttempts < 2 || maxAttempts > 32) {
            throw new IllegalStateException(
                "delivery.bim-lw.retry.max-attempts must be between 2 and 32"
            );
        }
        requireDurationBetween(
            initialBackoff,
            Duration.ofSeconds(1),
            Duration.ofDays(7),
            "initial-backoff"
        );
        requireDurationBetween(
            maxBackoff,
            initialBackoff,
            Duration.ofDays(7),
            "max-backoff"
        );
        requireDurationBetween(
            initialDelay,
            Duration.ofSeconds(1),
            Duration.ofMinutes(10),
            "initial-delay"
        );
        requireDurationBetween(
            pollDelay,
            Duration.ofMillis(100),
            Duration.ofMinutes(10),
            "poll-delay"
        );
        if (initialBackoff.getNano() != 0 || maxBackoff.getNano() != 0) {
            throw new IllegalStateException(
                "delivery.bim-lw.retry backoff durations must use whole seconds"
            );
        }
    }

    public RetryRequest retryRequest() {
        validate();
        return new RetryRequest(
            maxJobs,
            maxAttempts,
            initialBackoff,
            maxBackoff
        );
    }

    private static void requireDurationBetween(
        Duration value,
        Duration minimum,
        Duration maximum,
        String name
    ) {
        if (
            value == null
            || value.compareTo(minimum) < 0
            || value.compareTo(maximum) > 0
        ) {
            throw new IllegalStateException(
                "delivery.bim-lw.retry." + name + " is outside its safe bounds"
            );
        }
    }
}
