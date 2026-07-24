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
        NasScanCompletedEvent event = new NasScanCompletedEvent(
            11L, List.of(503L), 1L, Instant.now(), true, true);
        doThrow(new IllegalStateException("candidate fixture failure"))
            .when(service).handleCompletedScan(event);

        new StorageRelocationAmbiguityScanListener(service, new SyncTaskExecutor())
            .onNasScanCompleted(event);

        verify(service).handleCompletedScan(event);
    }

    @Test
    void rejectedGovernanceTaskDoesNotBreakScanCompletion() {
        StorageRelocationAmbiguityApplicationService service =
            mock(StorageRelocationAmbiguityApplicationService.class);
        TaskExecutor rejectedExecutor = mock(TaskExecutor.class);
        NasScanCompletedEvent event = new NasScanCompletedEvent(
            12L, List.of(503L), 1L, Instant.now(), true, true);
        doThrow(new TaskRejectedException("queue full"))
            .when(rejectedExecutor).execute(org.mockito.ArgumentMatchers.any(Runnable.class));

        new StorageRelocationAmbiguityScanListener(service, rejectedExecutor)
            .onNasScanCompleted(event);
    }
}
