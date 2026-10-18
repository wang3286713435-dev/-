package com.zhuoyu.delivery.app.bimlw;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;

/** Independent scheduler for the authoritative publication recovery loop. */
@ConditionalOnProperty(
    prefix = "delivery.bim-lw.activation",
    name = "worker",
    havingValue = "true",
    matchIfMissing = false
)
public final class BimLwV2CompletedPublicationRecoveryScheduler {

    private static final Logger log = LoggerFactory.getLogger(
        BimLwV2CompletedPublicationRecoveryScheduler.class
    );

    private final BimLwV2CompletedPublicationRecoveryLoop recoveryLoop;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public BimLwV2CompletedPublicationRecoveryScheduler(
        BimLwV2CompletedPublicationRecoveryLoop recoveryLoop
    ) {
        this.recoveryLoop = Objects.requireNonNull(
            recoveryLoop,
            "recoveryLoop"
        );
    }

    @Scheduled(
        initialDelayString = "${delivery.bim-lw.worker.publication-recovery-initial-delay:${delivery.bim-lw.worker.initial-delay:PT30S}}",
        fixedDelayString = "${delivery.bim-lw.worker.publication-recovery-poll-delay:${delivery.bim-lw.worker.poll-delay:PT5S}}"
    )
    public void tick() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            recoveryLoop.tick();
        } catch (RuntimeException failure) {
            log.warn(
                "BIM-LW publication recovery tick failed safely ({})",
                failure.getClass().getSimpleName()
            );
        } finally {
            running.set(false);
        }
    }
}
