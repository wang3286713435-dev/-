package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LeaseHeartbeat;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/** Keeps admission sampling independent of the single synchronous conversion. */
final class BimLwMacWorkerScheduler implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(BimLwMacWorkerScheduler.class);
    private final Runnable sample;
    private final BimLwMacScopedConsumer consumer;
    private final ScheduledExecutorService sampler = executor("bim-lw-mac-sample");
    private final ScheduledExecutorService worker = executor("bim-lw-mac-consume");
    private final AtomicBoolean started = new AtomicBoolean();

    BimLwMacWorkerScheduler(Runnable sample, BimLwMacScopedConsumer consumer) {
        this.sample = Objects.requireNonNull(sample);
        this.consumer = Objects.requireNonNull(consumer);
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!started.compareAndSet(false, true)) return;
        sampler.scheduleWithFixedDelay(reportFailures("health", sample), 0, 1, TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(reportFailures("queue", consumer::runOnce), 120, 5, TimeUnit.SECONDS);
    }

    private static Runnable reportFailures(String operation, Runnable task) {
        return new Runnable() {
            private String lastFailure;

            @Override public void run() {
                try {
                    task.run();
                    lastFailure = null;
                } catch (RuntimeException failure) {
                    String cause = diagnostic(failure);
                    if (!cause.equals(lastFailure)) {
                        LOG.warn("BIM_LW_MAC_TICK_BLOCKED operation={} cause={}", operation, cause);
                        lastFailure = cause;
                    }
                }
            }
        };
    }

    // Class and method names locate a failed stage without logging object URLs, credentials or file contents.
    static String diagnostic(Throwable failure) {
        var chain = new StringJoiner(" <- ");
        for (int depth = 0; failure != null && depth < 12; depth++, failure = failure.getCause()) {
            String detail = failure.getClass().getSimpleName();
            if (failure instanceof BusinessException business && business.getCode() != null
                && business.getCode().matches("[A-Z][A-Z0-9_]{1,95}")) {
                detail += "[" + business.getCode() + "]";
            } else if (failure instanceof SQLException sql) {
                detail += "[" + sql.getErrorCode() + "]";
            }
            for (var frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("com.zhuoyu.delivery.")) {
                    detail += "@" + frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1)
                        + "." + frame.getMethodName() + ":" + frame.getLineNumber();
                    break;
                }
            }
            chain.add(detail);
        }
        return chain.toString();
    }

    private static ScheduledExecutorService executor(String name) {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override public void close() {
        sampler.shutdownNow();
        worker.shutdownNow();
    }

    static final class LeaseScheduler implements BimLwV2LeaseHeartbeat.FixedDelayScheduler, AutoCloseable {
        private final ScheduledExecutorService leases = executor("bim-lw-mac-lease");

        @Override public BimLwV2LeaseHeartbeat.ScheduledTask scheduleWithFixedDelay(
            Runnable task, Duration initialDelay, Duration delay) {
            var future = leases.scheduleWithFixedDelay(task, initialDelay.toNanos(), delay.toNanos(), TimeUnit.NANOSECONDS);
            return () -> future.cancel(false);
        }

        @Override public void close() { leases.shutdownNow(); }
    }
}
