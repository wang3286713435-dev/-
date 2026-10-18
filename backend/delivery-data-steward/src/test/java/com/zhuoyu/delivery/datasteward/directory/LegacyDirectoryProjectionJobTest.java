package com.zhuoyu.delivery.datasteward.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class LegacyDirectoryProjectionJobTest {

    @Test
    void bootstrapsNewLegacyWorkspacesBeforeLookingForAutomaticWork() {
        LegacyDirectoryProjectionRepository repository =
            mock(LegacyDirectoryProjectionRepository.class);
        LegacyDirectoryProjectionService service = mock(LegacyDirectoryProjectionService.class);
        when(repository.findClaimableProjectIds(5)).thenReturn(List.of());
        LegacyDirectoryProjectionJob job = new LegacyDirectoryProjectionJob(
            repository, service, 500, 5, 300_000, 30_000);

        assertThat(job.runAutomaticBatch()).isZero();

        InOrder order = inOrder(repository);
        order.verify(repository).bootstrapMissingJobs(null);
        order.verify(repository).findClaimableProjectIds(5);
    }

    @Test
    void publishesLiveCoverageWhenAClaimedGenerationIsDrained() {
        LegacyDirectoryProjectionRepository repository =
            mock(LegacyDirectoryProjectionRepository.class);
        LegacyDirectoryProjectionService service = mock(LegacyDirectoryProjectionService.class);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 5001L, 5001L,
                "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        when(repository.claimProject(
            9L, "worker-a", Duration.ofMinutes(5), null
        )).thenReturn(Optional.of(lease));
        when(service.projectClaimedBatch(lease, 500, null)).thenReturn(
            new LegacyDirectoryProjectionService.BatchResult("DRAINED", 0, 5001L));
        when(service.publishClaimedProjection(lease, null)).thenReturn(
            new LegacyDirectoryProjectionRepository.PublishResult(
                "READY", 5001L, 5001L, 0L, 0));
        LegacyDirectoryProjectionJob job = new LegacyDirectoryProjectionJob(
            repository, service, 500, 5, 300_000, 30_000);

        LegacyDirectoryProjectionJob.RunResult result =
            job.runProjectBatch(9L, "worker-a");

        assertThat(result.status()).isEqualTo("READY");
        assertThat(result.generation()).isEqualTo(4L);
        verify(service).publishClaimedProjection(lease, null);
    }
}
