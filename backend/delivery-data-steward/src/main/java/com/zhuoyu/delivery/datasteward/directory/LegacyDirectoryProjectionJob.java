package com.zhuoyu.delivery.datasteward.directory;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
@FileWork(FileWorkGate.Kind.FILE_TASK)
public class LegacyDirectoryProjectionJob {

    private final LegacyDirectoryProjectionRepository repository;
    private final LegacyDirectoryProjectionService service;
    private final int batchSize;
    private final int automaticProjectLimit;
    private final Duration leaseDuration;
    private final Duration retryDelay;
    private final String automaticWorkerId = "directory-projection-" + UUID.randomUUID();

    public LegacyDirectoryProjectionJob(
        LegacyDirectoryProjectionRepository repository,
        LegacyDirectoryProjectionService service,
        @Value("${delivery.directory.projection.batch-size:500}") int batchSize,
        @Value("${delivery.directory.projection.automatic-project-limit:5}") int automaticProjectLimit,
        @Value("${delivery.directory.projection.lease-duration-ms:300000}") long leaseDurationMs,
        @Value("${delivery.directory.projection.retry-delay-ms:30000}") long retryDelayMs
    ) {
        this.repository = repository;
        this.service = service;
        this.batchSize = Math.max(1, Math.min(batchSize, 1000));
        this.automaticProjectLimit = Math.max(1, Math.min(automaticProjectLimit, 100));
        this.leaseDuration = Duration.ofMillis(Math.max(1000, leaseDurationMs));
        this.retryDelay = Duration.ofMillis(Math.max(0, retryDelayMs));
    }

    public RunResult runProjectBatch(Long projectId, String workerId) {
        if (projectId == null || workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("project id and worker id are required");
        }
        Optional<LegacyDirectoryProjectionRepository.ProjectionLease> claimed =
            repository.claimProject(projectId, workerId, leaseDuration, null);
        if (claimed.isEmpty()) {
            return new RunResult("IDLE", projectId, 0, 0, 0);
        }
        LegacyDirectoryProjectionRepository.ProjectionLease lease = claimed.orElseThrow();
        try {
            LegacyDirectoryProjectionService.BatchResult batch =
                service.projectClaimedBatch(lease, batchSize, null);
            if (!"DRAINED".equals(batch.status())) {
                return new RunResult(
                    batch.status(), projectId, lease.generation(),
                    batch.projectedCount(), batch.cursorFileId());
            }
            LegacyDirectoryProjectionRepository.PublishResult published =
                service.publishClaimedProjection(lease, null);
            return new RunResult(
                published.status(), projectId, lease.generation(), 0, batch.cursorFileId());
        } catch (RuntimeException exception) {
            repository.markRetry(
                lease,
                "PROJECTION_BATCH_FAILED",
                exception.getMessage(),
                retryDelay,
                null
            );
            return new RunResult(
                "RETRYABLE_FAILED", projectId, lease.generation(), 0, lease.cursorFileId());
        }
    }

    public int runAutomaticBatch() {
        repository.bootstrapMissingJobs(null);
        int attempted = 0;
        for (Long projectId : repository.findClaimableProjectIds(automaticProjectLimit)) {
            runProjectBatch(projectId, automaticWorkerId);
            attempted++;
        }
        return attempted;
    }

    public record RunResult(
        String status,
        Long projectId,
        long generation,
        int projectedCount,
        long cursorFileId
    ) {
    }
}
