package com.zhuoyu.delivery.datasteward.filetask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskCleanupPort.CleanupReason;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ResourceType;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskLease;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.annotation.PostConstruct;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

class FileTaskWorkerBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-08-16T02:00:00Z");
    private static final UUID TASK_ID =
        UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
    private static final String LEASE_TOKEN = "d".repeat(64);

    private FileTaskStore tasks;
    private ZipTaskArtifactStore artifacts;
    private DirectoryCopyTaskPort directoryCopies;
    private ZipTaskGenerationPort zipGeneration;
    private BatchTaskItemPort batches;
    private FileTaskCleanupPort cleanup;

    @BeforeEach
    void setUp() {
        tasks = mock(FileTaskStore.class);
        artifacts = mock(ZipTaskArtifactStore.class);
        directoryCopies = mock(DirectoryCopyTaskPort.class);
        zipGeneration = mock(ZipTaskGenerationPort.class);
        batches = mock(BatchTaskItemPort.class);
        cleanup = mock(FileTaskCleanupPort.class);
    }

    @Test
    void workerIsOptInAndHasNoAutomaticSchedulerLifecycle() {
        ConditionalOnProperty condition = FileTaskWorkerBoundary.class
            .getAnnotation(ConditionalOnProperty.class);

        assertThat(condition).isNotNull();
        assertThat(condition.prefix()).isEqualTo("delivery.file-task");
        assertThat(condition.name()).containsExactly("worker-enabled");
        assertThat(condition.havingValue()).isEqualTo("true");
        assertThat(condition.matchIfMissing()).isFalse();
        assertThat(Arrays.stream(FileTaskWorkerBoundary.class.getDeclaredMethods()))
            .noneMatch(method -> method.isAnnotationPresent(Scheduled.class))
            .noneMatch(method -> method.isAnnotationPresent(PostConstruct.class));
    }

    @Test
    void batchHeartbeatAndFencePreserveEveryItemOutcomeBeforeAggregateFailure() {
        TaskLease lease = lease(TaskType.BATCH);
        TaskItemSnapshot first = item(1, ResourceType.FILE);
        TaskItemSnapshot second = item(2, ResourceType.DIRECTORY);
        when(tasks.claimNext(
            TaskType.BATCH,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plusSeconds(30)
        )).thenReturn(Optional.of(lease));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plusSeconds(30))))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(first, second));
        ItemResult copied = new ItemResult(171L, null, 181L, 191L, 201L);
        when(batches.execute(any(), eq(first))).thenAnswer(invocation -> {
            FileTaskExecutionControl control = invocation.getArgument(0);
            assertThat(control.fence().leaseEpoch()).isEqualTo(3L);
            assertThat(control.fence().leaseToken()).isEqualTo(LEASE_TOKEN);
            control.heartbeat();
            return FileTaskItemOutcome.succeeded(copied);
        });
        when(batches.execute(any(), eq(second))).thenReturn(
            FileTaskItemOutcome.failed("BATCH_ITEM_REJECTED", "directory is locked")
        );
        FileTaskWorkerBoundary worker = worker();

        var run = worker.runNextBatch("worker-a");

        assertThat(run).get().satisfies(result -> {
            assertThat(result.taskUuid()).isEqualTo(TASK_ID);
            assertThat(result.state()).isEqualTo(TaskState.FAILED);
            assertThat(result.succeededItems()).isEqualTo(1);
            assertThat(result.failedItems()).isEqualTo(1);
        });
        verify(tasks).succeedItem(lease, 1, copied, NOW);
        verify(tasks).failItem(
            lease, 2, "BATCH_ITEM_REJECTED", "directory is locked", NOW
        );
        verify(tasks).updateProgress(lease, 1L, 2L, NOW);
        verify(tasks).updateProgress(lease, 2L, 2L, NOW);
        verify(tasks).fail(
            lease,
            "FILE_TASK_ITEMS_FAILED",
            "One or more file task items failed.",
            NOW
        );
        verify(batches, times(2)).execute(any(), any());
        ArgumentCaptor<FileTaskCleanupPort.CleanupRequest> cleanupRequest =
            ArgumentCaptor.forClass(FileTaskCleanupPort.CleanupRequest.class);
        verify(cleanup).onCleanupRequired(cleanupRequest.capture());
        assertThat(cleanupRequest.getValue().reason()).isEqualTo(CleanupReason.FAILURE);
        assertThat(cleanupRequest.getValue().fence().leaseToken()).isEqualTo(LEASE_TOKEN);
    }

    @Test
    void directoryCopyRunsThroughItsPortAndCompletesWithFencedItemResults() {
        TaskLease lease = lease(TaskType.DIRECTORY_COPY);
        TaskItemSnapshot item = item(1, ResourceType.DIRECTORY);
        ItemResult copied = new ItemResult(null, 281L, null, null, null);
        when(tasks.claimNext(
            TaskType.DIRECTORY_COPY,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plus(Duration.ofMinutes(30))
        )).thenReturn(Optional.of(lease));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plus(Duration.ofMinutes(30)))))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(item));
        when(directoryCopies.copy(any(), eq(item)))
            .thenReturn(FileTaskItemOutcome.succeeded(copied));

        var run = worker().runNextDirectoryCopy("worker-a");

        assertThat(run).get().extracting(FileTaskWorkerBoundary.RunResult::state)
            .isEqualTo(TaskState.SUCCEEDED);
        verify(tasks).startItem(lease, 1, NOW);
        verify(tasks).succeedItem(lease, 1, copied, NOW);
        verify(tasks).updateProgress(lease, 1L, 1L, NOW);
        verify(tasks).succeed(lease, new FileTaskStore.TaskResult(null, null), NOW);
        verifyNoInteractions(batches, zipGeneration, cleanup);
    }

    @Test
    void atomicDirectoryCopyPersistsTheOriginalFailureAfterRollingBackAllEffects() {
        TaskLease lease = lease(TaskType.DIRECTORY_COPY);
        TaskItemSnapshot first = item(1, ResourceType.DIRECTORY);
        TaskItemSnapshot second = item(2, ResourceType.FILE);
        when(tasks.claimNext(
            TaskType.DIRECTORY_COPY,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plus(Duration.ofMinutes(30))
        )).thenReturn(Optional.of(lease));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plus(Duration.ofMinutes(30)))))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(first, second));
        when(directoryCopies.copy(any(), eq(first))).thenReturn(
            FileTaskItemOutcome.failed(
                "FILE_TASK_TARGET_CHANGED",
                "Target directory changed during the atomic copy."
            )
        );

        var run = worker().runNextDirectoryCopy("worker-a");

        assertThat(run).get().satisfies(result -> {
            assertThat(result.state()).isEqualTo(TaskState.FAILED);
            assertThat(result.succeededItems()).isZero();
            assertThat(result.failedItems()).isEqualTo(2);
        });
        verify(tasks).failItem(
            lease, 1, "FILE_TASK_TARGET_CHANGED",
            "Target directory changed during the atomic copy.", NOW
        );
        verify(tasks).failItem(
            lease, 2, "FILE_TASK_TARGET_CHANGED",
            "Target directory changed during the atomic copy.", NOW
        );
        verify(tasks).fail(
            lease, "FILE_TASK_TARGET_CHANGED",
            "Target directory changed during the atomic copy.", NOW
        );
        ArgumentCaptor<FileTaskCleanupPort.CleanupRequest> request =
            ArgumentCaptor.forClass(FileTaskCleanupPort.CleanupRequest.class);
        verify(cleanup).onCleanupRequired(request.capture());
        assertThat(request.getValue().errorCode()).isEqualTo("FILE_TASK_TARGET_CHANGED");
    }

    @Test
    void zipRegistersReadyArtifactWithOriginalExpiryBeforeCompletingTask() {
        TaskLease lease = lease(TaskType.ZIP);
        TaskItemSnapshot item = item(1, ResourceType.FILE);
        UUID artifactId = UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86");
        ZipTaskGenerationPort.ZipOutput output = new ZipTaskGenerationPort.ZipOutput(
            artifactId,
            301L,
            401L,
            "c".repeat(64),
            8192L
        );
        when(tasks.claimNext(
            TaskType.ZIP,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plusSeconds(30)
        )).thenReturn(Optional.of(lease));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plusSeconds(30))))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(tasks.find(17L, TASK_ID)).thenReturn(Optional.of(task(TaskType.ZIP)));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(item));
        when(zipGeneration.generate(any(), eq(List.of(item)))).thenReturn(output);

        var run = worker().runNextZip("worker-a");

        assertThat(run).get().satisfies(result -> {
            assertThat(result.state()).isEqualTo(TaskState.SUCCEEDED);
            assertThat(result.succeededItems()).isEqualTo(1);
            assertThat(result.failedItems()).isZero();
        });
        ZipTaskArtifactStore.ArtifactInput artifact = new ZipTaskArtifactStore.ArtifactInput(
            artifactId,
            301L,
            401L,
            "c".repeat(64),
            8192L,
            NOW,
            NOW.plus(FileTaskStore.ZIP_RETENTION)
        );
        InOrder completion = org.mockito.Mockito.inOrder(artifacts, tasks);
        completion.verify(artifacts).registerReadyArtifact(lease, artifact);
        completion.verify(tasks).succeedItem(
            lease, 1, new ItemResult(null, null, null, null, null), NOW
        );
        completion.verify(tasks).succeed(
            lease, new FileTaskStore.TaskResult(301L, 401L), NOW
        );
        verifyNoInteractions(directoryCopies, batches, cleanup);
    }

    @Test
    void cooperativeCancellationStopsFencedWritesAndRequestsCleanup() {
        TaskLease lease = lease(TaskType.BATCH);
        TaskItemSnapshot item = item(1, ResourceType.FILE);
        when(tasks.claimNext(
            TaskType.BATCH,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plusSeconds(30)
        )).thenReturn(Optional.of(lease));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plusSeconds(30))))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(item));
        when(tasks.find(17L, TASK_ID)).thenReturn(Optional.of(
            task(TaskType.BATCH, TaskState.CANCELLED)
        ));
        when(batches.execute(any(), eq(item))).thenAnswer(invocation -> {
            FileTaskExecutionControl control = invocation.getArgument(0);
            control.throwIfCancellationRequested();
            return FileTaskItemOutcome.succeeded(
                new ItemResult(171L, null, 181L, 191L, 201L)
            );
        });

        var run = worker().runNextBatch("worker-a");

        assertThat(run).get().extracting(FileTaskWorkerBoundary.RunResult::state)
            .isEqualTo(TaskState.CANCELLED);
        verify(tasks, never()).succeedItem(any(), any(Integer.class), any(), any());
        verify(tasks, never()).failItem(
            any(), any(Integer.class), any(), any(), any()
        );
        verify(tasks, never()).succeed(any(), any(), any());
        verify(tasks, never()).fail(any(), any(), any(), any());
        ArgumentCaptor<FileTaskCleanupPort.CleanupRequest> request =
            ArgumentCaptor.forClass(FileTaskCleanupPort.CleanupRequest.class);
        verify(cleanup).onCleanupRequired(request.capture());
        assertThat(request.getValue().reason()).isEqualTo(CleanupReason.CANCELLED);
    }

    @Test
    void typedPortFailureIsPersistedOnTheItemAndRequestsFailureCleanup() {
        TaskLease lease = lease(TaskType.BATCH);
        TaskItemSnapshot item = item(1, ResourceType.FILE);
        when(tasks.claimNext(
            TaskType.BATCH,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plusSeconds(30)
        )).thenReturn(Optional.of(lease));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plusSeconds(30))))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(item));
        when(batches.execute(any(), eq(item))).thenThrow(
            new FileTaskExecutionException(
                "DATAHUB_BATCH_FAILED",
                "authoritative command rejected the item"
            )
        );

        var run = worker().runNextBatch("worker-a");

        assertThat(run).get().satisfies(result -> {
            assertThat(result.state()).isEqualTo(TaskState.FAILED);
            assertThat(result.failedItems()).isEqualTo(1);
        });
        verify(tasks).failItem(
            lease,
            1,
            "DATAHUB_BATCH_FAILED",
            "authoritative command rejected the item",
            NOW
        );
        verify(tasks).updateProgress(lease, 1L, 1L, NOW);
        verify(tasks).fail(
            lease, "FILE_TASK_ITEMS_FAILED", "One or more file task items failed.", NOW
        );
        verify(cleanup).onCleanupRequired(any());
    }

    @Test
    void staleHeartbeatStopsAllWritesAndRequestsLeaseLostCleanup() {
        TaskLease lease = lease(TaskType.BATCH);
        TaskItemSnapshot item = item(1, ResourceType.FILE);
        when(tasks.claimNext(
            TaskType.BATCH,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plusSeconds(30)
        )).thenReturn(Optional.of(lease));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(item));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plusSeconds(30))))
            .thenThrow(new BusinessException(
                "FILE_TASK_STALE_LEASE",
                "stale",
                HttpStatus.CONFLICT
            ));
        when(tasks.find(17L, TASK_ID)).thenReturn(Optional.of(
            task(TaskType.BATCH, TaskState.RUNNING)
        ));

        var run = worker().runNextBatch("worker-a");

        assertThat(run).get().extracting(FileTaskWorkerBoundary.RunResult::state)
            .isEqualTo(TaskState.RUNNING);
        verifyNoInteractions(batches);
        verify(tasks, never()).startItem(any(), any(Integer.class), any());
        verify(tasks, never()).fail(any(), any(), any(), any());
        ArgumentCaptor<FileTaskCleanupPort.CleanupRequest> request =
            ArgumentCaptor.forClass(FileTaskCleanupPort.CleanupRequest.class);
        verify(cleanup).onCleanupRequired(request.capture());
        assertThat(request.getValue().reason()).isEqualTo(CleanupReason.LEASE_LOST);
    }

    @Test
    void zipGenerationFailureFailsStartedItemsAndRequestsCleanupWithoutArtifact() {
        TaskLease lease = lease(TaskType.ZIP);
        TaskItemSnapshot item = item(1, ResourceType.FILE);
        when(tasks.claimNext(
            TaskType.ZIP,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plusSeconds(30)
        )).thenReturn(Optional.of(lease));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plusSeconds(30))))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(tasks.find(17L, TASK_ID)).thenReturn(Optional.of(task(TaskType.ZIP)));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(item));
        when(zipGeneration.generate(any(), eq(List.of(item)))).thenThrow(
            new FileTaskExecutionException(
                "DATAHUB_ZIP_FAILED",
                "authoritative ZIP generation failed"
            )
        );

        var run = worker().runNextZip("worker-a");

        assertThat(run).get().extracting(FileTaskWorkerBoundary.RunResult::state)
            .isEqualTo(TaskState.FAILED);
        verify(tasks).failItem(
            lease, 1, "DATAHUB_ZIP_FAILED", "authoritative ZIP generation failed", NOW
        );
        verify(tasks).updateProgress(lease, 1L, 1L, NOW);
        verify(tasks).fail(
            lease, "DATAHUB_ZIP_FAILED", "authoritative ZIP generation failed", NOW
        );
        verify(artifacts, never()).registerReadyArtifact(any(), any());
        ArgumentCaptor<FileTaskCleanupPort.CleanupRequest> request =
            ArgumentCaptor.forClass(FileTaskCleanupPort.CleanupRequest.class);
        verify(cleanup).onCleanupRequired(request.capture());
        assertThat(request.getValue().reason()).isEqualTo(CleanupReason.FAILURE);
        assertThat(request.getValue().errorCode()).isEqualTo("DATAHUB_ZIP_FAILED");
    }

    @Test
    void recoveredBatchSkipsPersistedSuccessAndResumesTheRunningItem() {
        TaskLease lease = lease(TaskType.BATCH);
        TaskItemSnapshot completed = itemWithState(
            1,
            ResourceType.FILE,
            ItemState.SUCCEEDED,
            new ItemResult(171L, null, 181L, 191L, 201L)
        );
        TaskItemSnapshot running = itemWithState(
            2,
            ResourceType.FILE,
            ItemState.RUNNING,
            null
        );
        ItemResult resumedResult = new ItemResult(172L, null, 182L, 192L, 202L);
        when(tasks.claimNext(
            TaskType.BATCH,
            "worker-a",
            LEASE_TOKEN,
            NOW,
            NOW.plusSeconds(30)
        )).thenReturn(Optional.of(lease));
        when(tasks.heartbeat(any(), eq(NOW), eq(NOW.plusSeconds(30))))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(tasks.items(17L, TASK_ID)).thenReturn(List.of(completed, running));
        when(batches.execute(any(), eq(running)))
            .thenReturn(FileTaskItemOutcome.succeeded(resumedResult));

        var run = worker().runNextBatch("worker-a");

        assertThat(run).get().satisfies(result -> {
            assertThat(result.state()).isEqualTo(TaskState.SUCCEEDED);
            assertThat(result.succeededItems()).isEqualTo(2);
        });
        verify(batches, never()).execute(any(), eq(completed));
        verify(batches).execute(any(), eq(running));
        verify(tasks, never()).startItem(any(), any(Integer.class), any());
        verify(tasks).succeedItem(lease, 2, resumedResult, NOW);
        verify(tasks).updateProgress(lease, 2L, 2L, NOW);
    }

    private FileTaskWorkerBoundary worker() {
        return new FileTaskWorkerBoundary(
            tasks,
            artifacts,
            directoryCopies,
            zipGeneration,
            batches,
            cleanup,
            new TransactionOperations() {
                @Override
                public <T> T execute(TransactionCallback<T> callback) {
                    return callback.doInTransaction(null);
                }
            },
            Clock.fixed(NOW, ZoneOffset.UTC),
            Duration.ofSeconds(30),
            () -> LEASE_TOKEN
        );
    }

    private static TaskLease lease(TaskType taskType) {
        return new TaskLease(
            91L,
            TASK_ID,
            17L,
            taskType,
            "worker-a",
            3L,
            LEASE_TOKEN,
            7L,
            NOW.plusSeconds(30)
        );
    }

    private static TaskItemSnapshot item(int ordinal, ResourceType type) {
        return itemWithState(ordinal, type, ItemState.PENDING, null);
    }

    private static TaskItemSnapshot itemWithState(
        int ordinal,
        ResourceType type,
        ItemState state,
        ItemResult result
    ) {
        boolean file = type == ResourceType.FILE;
        return new TaskItemSnapshot(
            100L + ordinal,
            17L,
            91L,
            ordinal,
            type,
            file ? 70L + ordinal : null,
            file ? null : 80L + ordinal,
            file ? 90L + ordinal : null,
            file ? "a".repeat(64) : null,
            file ? 1024L : null,
            "item-" + ordinal,
            4L,
            state,
            null,
            null,
            result == null ? null : result.fileId(),
            result == null ? null : result.directoryId(),
            result == null ? null : result.revisionId(),
            result == null ? null : result.storageObjectId(),
            result == null ? null : result.objectVersionId(),
            0L,
            state == ItemState.PENDING ? null : NOW,
            state == ItemState.PENDING || state == ItemState.RUNNING ? null : NOW,
            NOW,
            NOW
        );
    }

    private static TaskSnapshot task(TaskType taskType) {
        return task(taskType, TaskState.RUNNING);
    }

    private static TaskSnapshot task(TaskType taskType, TaskState state) {
        Instant expiry = taskType == TaskType.ZIP
            ? NOW.plus(FileTaskStore.ZIP_RETENTION)
            : null;
        return new TaskSnapshot(
            91L,
            TASK_ID,
            17L,
            taskType,
            "request-1",
            "b".repeat(64),
            29L,
            state,
            0L,
            1L,
            7L,
            "worker-a",
            3L,
            LEASE_TOKEN,
            NOW.plusSeconds(30),
            NOW,
            null,
            null,
            null,
            null,
            expiry,
            NOW,
            NOW,
            null,
            NOW,
            NOW
        );
    }
}
