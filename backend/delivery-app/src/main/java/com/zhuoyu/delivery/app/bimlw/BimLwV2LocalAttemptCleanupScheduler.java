package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2LocalAttemptCleanupService;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;

/** Independent scheduler for worker-local attempt directory recovery. */
@ConditionalOnProperty(
    prefix = "delivery.bim-lw.activation",
    name = "worker",
    havingValue = "true",
    matchIfMissing = false
)
public final class BimLwV2LocalAttemptCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(
        BimLwV2LocalAttemptCleanupScheduler.class
    );

    private final BimLwV2LocalAttemptCleanupService cleanup;
    private final BimLwV2WorkerProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public BimLwV2LocalAttemptCleanupScheduler(
        BimLwV2LocalAttemptCleanupService cleanup,
        BimLwV2WorkerProperties properties
    ) {
        this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    @Scheduled(
        initialDelayString = "${delivery.bim-lw.worker.local-cleanup-initial-delay:PT30S}",
        fixedDelayString = "${delivery.bim-lw.worker.local-cleanup-poll-delay:PT30S}"
    )
    public void tick() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            BimLwV2LocalAttemptCleanupService.CleanupResult result =
                cleanup.reap(
                properties.getLocalCleanupBatchSize(),
                properties.getLocalCleanupLeaseDuration().toSeconds()
            );
            if (result.blocked() > 0 || result.retried() > 0) {
                log.warn(
                    "BIM-LW local cleanup requires attention; claimed={}, retried={}, blocked={}",
                    result.claimed(),
                    result.retried(),
                    result.blocked()
                );
            }
        } catch (RuntimeException failure) {
            log.warn(
                "BIM-LW local cleanup tick failed safely ({})",
                failure.getClass().getSimpleName()
            );
        } finally {
            running.set(false);
        }
    }
}
