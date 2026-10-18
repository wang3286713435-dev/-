package com.zhuoyu.delivery.datasteward.directory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    prefix = "delivery.directory.projection",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = false
)
public class LegacyDirectoryProjectionScheduler {

    private static final Logger log = LoggerFactory.getLogger(
        LegacyDirectoryProjectionScheduler.class);

    private final LegacyDirectoryProjectionJob job;

    public LegacyDirectoryProjectionScheduler(LegacyDirectoryProjectionJob job) {
        this.job = job;
    }

    @Scheduled(
        fixedDelayString = "${delivery.directory.projection.fixed-delay-ms:30000}",
        initialDelayString = "${delivery.directory.projection.initial-delay-ms:30000}"
    )
    public void runScheduledBatch() {
        try {
            job.runAutomaticBatch();
        } catch (RuntimeException exception) {
            log.warn("Legacy directory projection scheduler failed: {}", exception.getMessage());
        }
    }
}
