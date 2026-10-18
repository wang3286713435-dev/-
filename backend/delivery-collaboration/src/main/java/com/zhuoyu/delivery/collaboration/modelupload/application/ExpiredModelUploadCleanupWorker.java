package com.zhuoyu.delivery.collaboration.modelupload.application;

import com.zhuoyu.delivery.collaboration.modelupload.repository.JdbcModelUploadSessionRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.StagedUploadApplicationService;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("!main-directory-v82-candidate")
@ConditionalOnProperty(
    prefix = "delivery.collaboration.model-upload-cleanup",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = false
)
public class ExpiredModelUploadCleanupWorker {

    private static final Logger log = LoggerFactory.getLogger(ExpiredModelUploadCleanupWorker.class);
    private static final int BATCH_SIZE = 50;

    private final JdbcModelUploadSessionRepository repository;
    private final StagedUploadApplicationService stagedUploads;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public ExpiredModelUploadCleanupWorker(
        JdbcModelUploadSessionRepository repository,
        StagedUploadApplicationService stagedUploads,
        Clock clock
    ) {
        this.repository = repository;
        this.stagedUploads = stagedUploads;
        this.clock = clock;
    }

    @Scheduled(
        initialDelayString = "${delivery.collaboration.model-upload-cleanup.initial-delay-ms:300000}",
        fixedDelayString = "${delivery.collaboration.model-upload-cleanup.interval-ms:300000}"
    )
    public void cleanupExpiredUploads() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            Instant now = clock.instant();
            repository.expireDue(now);
            for (String sessionId : repository.findCleanupCandidateIds(BATCH_SIZE)) {
                try {
                    // Storage I/O is deliberately outside any member/database transaction.
                    stagedUploads.cleanup(sessionId, now);
                } catch (RuntimeException failure) {
                    log.warn("Model upload cleanup will retry for sessionId={}", sessionId);
                }
            }
        } finally {
            running.set(false);
        }
    }
}
