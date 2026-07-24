package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;

class StorageRelocationAmbiguityScanListenerTest {

    @Test
    void delegatesCompletedScanWithoutPropagatingGovernanceFailure() {
        StorageRelocationAmbiguityApplicationService service =
            mock(StorageRelocationAmbiguityApplicationService.class);
        StorageHighConfidenceSourceGovernanceApplicationService highConfidenceService =
            mock(StorageHighConfidenceSourceGovernanceApplicationService.class);
        StorageFileSourceGovernanceApplicationService fileSourceService =
            mock(StorageFileSourceGovernanceApplicationService.class);
        NasScanCompletedEvent event = new NasScanCompletedEvent(
            11L, List.of(503L), 1L, Instant.now(), true, true);
        doThrow(new IllegalStateException("candidate fixture failure"))
            .when(service).handleCompletedScan(event);

        new StorageRelocationAmbiguityScanListener(
            service, highConfidenceService, fileSourceService, new SyncTaskExecutor())
            .onNasScanCompleted(event);

        verify(service).handleCompletedScan(event);
        verify(highConfidenceService).recordCompletedScanEvidence(event);
        verify(highConfidenceService).applyCompletedScanHighConfidence(event);
        verify(fileSourceService).refreshProjects(event.projectIds());
    }

    @Test
    void rejectedGovernanceTaskDoesNotBreakScanCompletion() {
        StorageRelocationAmbiguityApplicationService service =
            mock(StorageRelocationAmbiguityApplicationService.class);
        StorageHighConfidenceSourceGovernanceApplicationService highConfidenceService =
            mock(StorageHighConfidenceSourceGovernanceApplicationService.class);
        StorageFileSourceGovernanceApplicationService fileSourceService =
            mock(StorageFileSourceGovernanceApplicationService.class);
        TaskExecutor rejectedExecutor = mock(TaskExecutor.class);
        NasScanCompletedEvent event = new NasScanCompletedEvent(
            12L, List.of(503L), 1L, Instant.now(), true, true);
        doThrow(new TaskRejectedException("queue full"))
            .when(rejectedExecutor).execute(org.mockito.ArgumentMatchers.any(Runnable.class));

        new StorageRelocationAmbiguityScanListener(
            service, highConfidenceService, fileSourceService, rejectedExecutor)
            .onNasScanCompleted(event);
    }
}
