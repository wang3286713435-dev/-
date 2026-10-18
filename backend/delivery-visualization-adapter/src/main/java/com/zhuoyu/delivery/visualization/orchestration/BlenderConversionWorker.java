package com.zhuoyu.delivery.visualization.orchestration;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.visualization.orchestration.BlenderConversionExecutor.ConversionOutputs;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewRepository.ConversionJobRecord;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!main-directory-v82-candidate")
public class BlenderConversionWorker {

    private static final Logger log = LoggerFactory.getLogger(BlenderConversionWorker.class);
    private static final String MODULE_CODE = "visualization-adapter";

    private final BlenderProviderService providerService;
    private final NativePreviewRepository repository;
    private final BlenderConversionExecutor executor;
    private final AuditLogApplicationService auditLogApplicationService;
    private ScheduledExecutorService scheduler;

    public BlenderConversionWorker(
        BlenderProviderService providerService,
        NativePreviewRepository repository,
        BlenderConversionExecutor executor,
        AuditLogApplicationService auditLogApplicationService
    ) {
        this.providerService = providerService;
        this.repository = repository;
        this.executor = executor;
        this.auditLogApplicationService = auditLogApplicationService;
    }

    @PostConstruct
    public void start() {
        BlenderProperties properties = providerService.properties();
        int concurrency = Math.max(1, Math.min(properties.getMaxConcurrency(), 4));
        scheduler = Executors.newScheduledThreadPool(concurrency, runnable -> {
            Thread thread = new Thread(runnable, "blender-conversion-worker");
            thread.setDaemon(true);
            return thread;
        });
        for (int index = 0; index < concurrency; index++) {
            String workerId = "blender-" + UUID.randomUUID().toString().substring(0, 8);
            scheduler.scheduleWithFixedDelay(() -> pollSafely(workerId), 2,
                Math.max(properties.getPollIntervalSeconds(), 1), TimeUnit.SECONDS);
        }
        log.info("Blender conversion worker initialized (enabled: {}, concurrency: {})",
            properties.isEnabled(), concurrency);
    }

    @PreDestroy
    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            boolean interrupted = false;
            try {
                if (!scheduler.awaitTermination(10, TimeUnit.SECONDS)) {
                    log.warn("Blender conversion worker shutdown exceeded the sanitized wait limit");
                }
            } catch (InterruptedException exception) {
                interrupted = true;
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            log.info("Blender conversion worker stopped");
        }
    }

    void pollSafely(String workerId) {
        if (!providerService.status().available()) {
            return;
        }
        try {
            repository.claimNextBlenderJob(workerId, effectiveLeaseSeconds()).ifPresent(job -> process(job, workerId));
        } catch (Exception exception) {
            log.warn("Blender worker poll failed with a sanitized internal error");
        }
    }

    private void process(ConversionJobRecord job, String workerId) {
        repository.failRunningAttemptsAfterLeaseRecovery(job.id(), workerId, job.requestedBy());
        Long attemptId = repository.insertAttempt(job.id(), "BLENDER", job.attemptCount(), job.requestedBy());
        try {
            ConversionOutputs outputs = executor.execute(job, attemptId, workerId);
            repository.completeAttempt(attemptId, outputs.glbObjectId(), outputs.thumbnailObjectId(),
                outputs.durationMs(), job.requestedBy());
            repository.completeJob(job.id(), job.requestedBy());
            auditLogApplicationService.record(job.projectId(), MODULE_CODE,
                "visualization.blender_preview.ready", "CONVERSION_JOB", String.valueOf(job.id()),
                job.requestedBy(), Map.of("fileId", job.fileId(), "attemptId", attemptId,
                    "provider", "BLENDER", "profile", "QUICK_3D"));
        } catch (BlenderWorkerException exception) {
            failAfterInterruptedConversion(job, attemptId, exception);
        } catch (Exception exception) {
            fail(job, attemptId, "BLENDER_CONVERSION_FAILED",
                "Blender 快速预览转换失败，平台未修改源对象。");
        }
    }

    private void failAfterInterruptedConversion(
        ConversionJobRecord job,
        Long attemptId,
        BlenderWorkerException exception
    ) {
        boolean interrupted = Thread.interrupted();
        try {
            fail(job, attemptId, exception.code(), exception.getMessage());
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void fail(ConversionJobRecord job, Long attemptId, String code, String message) {
        String safeMessage = message == null || message.isBlank()
            ? "Blender 快速预览转换失败。"
            : message.substring(0, Math.min(message.length(), 500));
        repository.failAttempt(attemptId, code, safeMessage, job.requestedBy());
        repository.failJob(job.id(), code, safeMessage, job.requestedBy());
        auditLogApplicationService.record(job.projectId(), MODULE_CODE,
            "visualization.blender_preview.failed", "CONVERSION_JOB", String.valueOf(job.id()),
            job.requestedBy(), Map.of("fileId", job.fileId(), "attemptId", attemptId,
                "provider", "BLENDER", "failureCode", code));
    }

    private int effectiveLeaseSeconds() {
        BlenderProperties properties = providerService.properties();
        return Math.max(properties.getLeaseSeconds(), properties.getTimeoutSeconds() + 30);
    }
}
