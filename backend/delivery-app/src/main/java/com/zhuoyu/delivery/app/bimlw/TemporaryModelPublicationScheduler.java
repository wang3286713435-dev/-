package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationProperties;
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
    prefix = "delivery.bim-lw.temp-publish",
    name = "scheduler-enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class TemporaryModelPublicationScheduler implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(TemporaryModelPublicationScheduler.class);

    private final TemporaryModelPublicationOrchestrator orchestrator;
    private final TemporaryModelPublicationProperties properties;
    private final ScheduledExecutorService executor;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean advancing = new AtomicBoolean();

    public TemporaryModelPublicationScheduler(
        TemporaryModelPublicationOrchestrator orchestrator,
        TemporaryModelPublicationProperties properties
    ) {
        this.orchestrator = Objects.requireNonNull(orchestrator);
        this.properties = Objects.requireNonNull(properties);
        this.executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "temp-model-publish");
            thread.setDaemon(true);
            return thread;
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!started.compareAndSet(false, true) || !properties.isEnabled()) {
            return;
        }
        executor.scheduleWithFixedDelay(this::runAdvanceSafely, 3_000L, properties.getPollIntervalMs(), TimeUnit.MILLISECONDS);
        executor.scheduleWithFixedDelay(this::runCleanupSafely, 30_000L, 60_000L, TimeUnit.MILLISECONDS);
    }

    public void triggerNow() {
        if (!properties.isEnabled() || executor.isShutdown()) {
            return;
        }
        executor.execute(this::runAdvanceSafely);
    }

    private void runAdvanceSafely() {
        if (!advancing.compareAndSet(false, true)) {
            return;
        }
        try {
            orchestrator.advancePending();
        } catch (RuntimeException exception) {
            LOG.warn("TEMP_MODEL_ADVANCE_BLOCKED err={}", exception.getClass().getSimpleName());
        } finally {
            advancing.set(false);
        }
    }

    private void runCleanupSafely() {
        try {
            orchestrator.expireAndCleanupCos();
        } catch (RuntimeException exception) {
            LOG.warn("TEMP_MODEL_CLEANUP_BLOCKED err={}", exception.getClass().getSimpleName());
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
