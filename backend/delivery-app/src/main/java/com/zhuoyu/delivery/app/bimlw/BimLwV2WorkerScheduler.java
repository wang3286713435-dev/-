package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2WorkerLoop;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;

@ConditionalOnProperty(
    prefix = "delivery.bim-lw.activation",
    name = "worker",
    havingValue = "true",
    matchIfMissing = false
)
public final class BimLwV2WorkerScheduler {

    private static final Logger log = LoggerFactory.getLogger(
        BimLwV2WorkerScheduler.class
    );

    private final BimLwV2WorkerLoop workerLoop;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public BimLwV2WorkerScheduler(BimLwV2WorkerLoop workerLoop) {
        this.workerLoop = Objects.requireNonNull(workerLoop, "workerLoop");
    }

    @Scheduled(
        initialDelayString = "${delivery.bim-lw.worker.initial-delay:PT30S}",
        fixedDelayString = "${delivery.bim-lw.worker.poll-delay:PT5S}"
    )
    public void tick() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            workerLoop.tick();
        } catch (RuntimeException failure) {
            log.warn(
                "BIM-LW candidate worker tick failed safely ({})",
                failure.getClass().getSimpleName()
            );
        } finally {
            running.set(false);
        }
    }
}
