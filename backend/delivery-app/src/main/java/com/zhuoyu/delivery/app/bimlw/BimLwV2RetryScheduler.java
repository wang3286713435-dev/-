package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryCoordinator;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;

@ConditionalOnProperty(
    prefix = "delivery.bim-lw.activation",
    name = "retry",
    havingValue = "true",
    matchIfMissing = false
)
public final class BimLwV2RetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(
        BimLwV2RetryScheduler.class
    );

    private final BimLwV2RetryCoordinator coordinator;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public BimLwV2RetryScheduler(BimLwV2RetryCoordinator coordinator) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    @Scheduled(
        initialDelayString = "${delivery.bim-lw.retry.initial-delay:PT30S}",
        fixedDelayString = "${delivery.bim-lw.retry.poll-delay:PT30S}"
    )
    public void tick() {
        if (!running.compareAndSet(false, true)) return;
        try {
            coordinator.tick();
        } catch (RuntimeException failure) {
            log.warn(
                "BIM-LW retry tick failed closed ({})",
                failure.getClass().getSimpleName()
            );
        } finally {
            running.set(false);
        }
    }
}
