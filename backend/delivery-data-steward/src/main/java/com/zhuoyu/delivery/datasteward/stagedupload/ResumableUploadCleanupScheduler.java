package com.zhuoyu.delivery.datasteward.stagedupload;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Performs bounded cleanup of cancelled or expired upload staging objects. */
@Component
@ConditionalOnProperty(
    prefix = "delivery.file-upload.cleanup",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class ResumableUploadCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(ResumableUploadCleanupScheduler.class);

    private final ResumableUploadCleanupApplicationService cleanup;
    private final String leaseOwner = "resumable-upload-cleanup-" + UUID.randomUUID();

    public ResumableUploadCleanupScheduler(ResumableUploadCleanupApplicationService cleanup) {
        this.cleanup = cleanup;
    }

    @Scheduled(
        initialDelayString = "${delivery.file-upload.cleanup.initial-delay-ms:120000}",
        fixedDelayString = "${delivery.file-upload.cleanup.fixed-delay-ms:60000}"
    )
    public void runScheduledCleanup() {
        try {
            ResumableUploadCleanupApplicationService.CleanupRunResult result = cleanup.runOnce(leaseOwner, null);
            if (result.claimed() > 0) {
                log.info("Resumable upload cleanup claimed={}, cleaned={}, retrying={}",
                    result.claimed(), result.cleaned(), result.retrying());
            }
        } catch (RuntimeException exception) {
            log.warn("Resumable upload cleanup failed: {}", exception.getMessage());
        }
    }
}
