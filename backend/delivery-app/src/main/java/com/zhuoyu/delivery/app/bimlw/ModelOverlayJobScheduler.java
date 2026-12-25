package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.integration.collaboration.CollaborationModelOverlayGatewayAdapter;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = "delivery.collaboration.model-overlay.enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class ModelOverlayJobScheduler implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ModelOverlayJobScheduler.class);
    private static final long INITIAL_DELAY_MS = 4_000L;
    private static final long POLL_INTERVAL_MS = 3_000L;

    private final CollaborationModelOverlayGatewayAdapter overlayAdapter;
    private final ScheduledExecutorService executor;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean advancing = new AtomicBoolean();

    public ModelOverlayJobScheduler(CollaborationModelOverlayGatewayAdapter overlayAdapter) {
        this.overlayAdapter = Objects.requireNonNull(overlayAdapter);
        this.executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "model-overlay-jobs");
            thread.setDaemon(true);
            return thread;
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        executor.scheduleWithFixedDelay(this::runAdvanceSafely, INITIAL_DELAY_MS, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void runAdvanceSafely() {
        if (!advancing.compareAndSet(false, true)) {
            return;
        }
        try {
            overlayAdapter.advancePendingOverlayJobs();
        } catch (RuntimeException ex) {
            LOG.warn("OVERLAY_JOB_SCHEDULER_TICK_FAILED err={}", ex.getClass().getSimpleName());
        } finally {
            advancing.set(false);
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
