package com.zhuoyu.delivery.datasteward.filetask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskApplicationService.CreateTaskCommand;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.CreateTask;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ResourceType;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemInput;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.DownloadGrant;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

class FileTaskApplicationServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-16T02:00:00Z");
    private static final UUID FIRST_TASK_ID =
        UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
    private static final UUID SECOND_TASK_ID =
        UUID.fromString("3435e6c8-15f2-4d3d-8ce9-42d40ad9629a");

    @Test
    void productionConstructorIsExplicitlySelectedForSpring() {
        assertThat(FileTaskApplicationService.class.getDeclaredConstructors())
            .filteredOn(constructor -> constructor.isAnnotationPresent(Autowired.class))
            .singleElement()
            .satisfies(constructor -> assertThat(constructor.getParameterTypes())
                .containsExactly(FileTaskStore.class, ZipTaskArtifactStore.class));
    }

    @Test
    void createsDirectoryCopyFromFrozenItemsWithAStableReplayHash() {
        FileTaskStore tasks = mock(FileTaskStore.class);
        ZipTaskArtifactStore artifacts = mock(ZipTaskArtifactStore.class);
        when(tasks.createOrFind(any())).thenAnswer(invocation -> snapshot(
            invocation.getArgument(0, CreateTask.class)
        ));
        when(tasks.items(17L, FIRST_TASK_ID)).thenReturn(List.of());
        CreateTaskCommand command = new CreateTaskCommand(
            17L,
            "copy-request-1",
            29L,
            List.of(fileItem())
        );
        Supplier<UUID> taskIds = new Supplier<>() {
            private int calls;

            @Override
            public UUID get() {
                return calls++ == 0 ? FIRST_TASK_ID : SECOND_TASK_ID;
            }
        };
        FileTaskApplicationService service = new FileTaskApplicationService(
            tasks,
            artifacts,
            Clock.fixed(NOW, ZoneOffset.UTC),
            taskIds,
            bytes -> "unused-ticket"
        );

        var first = service.createDirectoryCopy(command);
        service.createDirectoryCopy(command);

        ArgumentCaptor<CreateTask> requests = ArgumentCaptor.forClass(CreateTask.class);
        verify(tasks, org.mockito.Mockito.times(2)).createOrFind(requests.capture());
        assertThat(requests.getAllValues())
            .extracting(CreateTask::taskType)
            .containsOnly(TaskType.DIRECTORY_COPY);
        assertThat(requests.getAllValues())
            .extracting(CreateTask::requestHash)
            .containsOnly(requests.getValue().requestHash());
        assertThat(requests.getAllValues())
            .extracting(CreateTask::taskUuid)
            .containsExactly(FIRST_TASK_ID, SECOND_TASK_ID);
        assertThat(requests.getValue().items()).containsExactly(fileItem());
        assertThat(requests.getValue().expiresAt()).isNull();
        assertThat(first.task().taskUuid()).isEqualTo(FIRST_TASK_ID);
    }

    @Test
    void createsZipAndBatchWithTheirDistinctLifecyclesAndHashes() {
        FileTaskStore tasks = mock(FileTaskStore.class);
        ZipTaskArtifactStore artifacts = mock(ZipTaskArtifactStore.class);
        when(tasks.createOrFind(any())).thenAnswer(invocation -> snapshot(
            invocation.getArgument(0, CreateTask.class)
        ));
        when(tasks.items(any(Long.class), any(UUID.class))).thenReturn(List.of());
        FileTaskApplicationService service = service(tasks, artifacts);
        CreateTaskCommand command = new CreateTaskCommand(
            17L,
            "request-1",
            29L,
            List.of(fileItem())
        );

        service.createZip(command);
        service.createBatch(command);

        ArgumentCaptor<CreateTask> requests = ArgumentCaptor.forClass(CreateTask.class);
        verify(tasks, org.mockito.Mockito.times(2)).createOrFind(requests.capture());
        CreateTask zip = requests.getAllValues().get(0);
        CreateTask batch = requests.getAllValues().get(1);
        assertThat(zip.taskType()).isEqualTo(TaskType.ZIP);
        assertThat(zip.expiresAt()).isEqualTo(NOW.plus(FileTaskStore.ZIP_RETENTION));
        assertThat(batch.taskType()).isEqualTo(TaskType.BATCH);
        assertThat(batch.expiresAt()).isNull();
        assertThat(batch.requestHash()).isNotEqualTo(zip.requestHash());
    }

    @Test
    void readsAndCancelsByProjectAndExpectedVersionThenRevokesZipTickets() {
        FileTaskStore tasks = mock(FileTaskStore.class);
        ZipTaskArtifactStore artifacts = mock(ZipTaskArtifactStore.class);
        CreateTask zipRequest = new CreateTask(
            FIRST_TASK_ID,
            17L,
            TaskType.ZIP,
            "zip-request-1",
            "b".repeat(64),
            29L,
            NOW,
            NOW.plus(FileTaskStore.ZIP_RETENTION),
            List.of(fileItem())
        );
        TaskSnapshot task = snapshot(zipRequest);
        TaskItemSnapshot item = itemSnapshot();
        when(tasks.find(17L, FIRST_TASK_ID)).thenReturn(Optional.of(task));
        when(tasks.items(17L, FIRST_TASK_ID)).thenReturn(List.of(item));
        FileTaskApplicationService service = service(tasks, artifacts);

        assertThat(service.find(17L, FIRST_TASK_ID))
            .get()
            .extracting(view -> view.items().getFirst())
            .isEqualTo(item);
        var cancelled = service.cancel(17L, FIRST_TASK_ID, 6L);

        verify(tasks).cancel(17L, FIRST_TASK_ID, 6L, NOW);
        verify(artifacts).revokeDownloadTickets(17L, FIRST_TASK_ID, NOW);
        assertThat(cancelled.task()).isEqualTo(task);
    }

    @Test
    void issuesAndConsumesOpaqueTicketsOnlyAfterReadyArtifactLookup() {
        FileTaskStore tasks = mock(FileTaskStore.class);
        ZipTaskArtifactStore artifacts = mock(ZipTaskArtifactStore.class);
        UUID artifactId = UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86");
        DownloadGrant grant = new DownloadGrant(
            17L,
            FIRST_TASK_ID,
            artifactId,
            301L,
            401L,
            "c".repeat(64),
            8192L
        );
        when(artifacts.findReadyArtifact(17L, FIRST_TASK_ID, artifactId, NOW))
            .thenReturn(Optional.of(grant));
        when(artifacts.consumeDownloadTicket(any(), org.mockito.ArgumentMatchers.eq(29L),
            org.mockito.ArgumentMatchers.eq(NOW))).thenReturn(Optional.of(grant));
        FileTaskApplicationService service = service(tasks, artifacts);

        var ticket = service.issueZipDownloadTicket(17L, FIRST_TASK_ID, artifactId, 29L);
        var consumed = service.consumeZipDownloadTicket(ticket.token(), 29L);

        ArgumentCaptor<String> digest = ArgumentCaptor.forClass(String.class);
        verify(artifacts).issueDownloadTicket(
            org.mockito.ArgumentMatchers.eq(17L),
            org.mockito.ArgumentMatchers.eq(FIRST_TASK_ID),
            org.mockito.ArgumentMatchers.eq(artifactId),
            digest.capture(),
            org.mockito.ArgumentMatchers.eq(29L),
            org.mockito.ArgumentMatchers.eq(NOW),
            org.mockito.ArgumentMatchers.eq(NOW.plusSeconds(300))
        );
        assertThat(digest.getValue()).matches("[0-9a-f]{64}").isNotEqualTo(ticket.token());
        assertThat(ticket.artifact()).isEqualTo(grant);
        assertThat(consumed).contains(grant);
    }

    @Test
    void mapsInternalCancelVersionConflictToTheFrozenPublicTaskStateCode() {
        FileTaskStore tasks = mock(FileTaskStore.class);
        ZipTaskArtifactStore artifacts = mock(ZipTaskArtifactStore.class);
        CreateTask request = new CreateTask(
            FIRST_TASK_ID,
            17L,
            TaskType.ZIP,
            "zip-cancel-conflict",
            "b".repeat(64),
            29L,
            NOW,
            NOW.plus(FileTaskStore.ZIP_RETENTION),
            List.of(fileItem())
        );
        TaskSnapshot task = snapshot(request);
        when(tasks.find(17L, FIRST_TASK_ID)).thenReturn(Optional.of(task));
        doThrow(new BusinessException(
            "FILE_TASK_VERSION_CONFLICT", "internal", HttpStatus.CONFLICT
        )).when(tasks).cancel(17L, FIRST_TASK_ID, 6L, NOW);
        FileTaskApplicationService service = service(tasks, artifacts);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            service.cancel(17L, FIRST_TASK_ID, 6L)
        ).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STATE_INVALID"));

        verify(artifacts, never()).revokeDownloadTickets(any(Long.class), any(), any());
    }

    @Test
    void rejectsTicketIssuanceBeforeGeneratingAnythingWhenArtifactIsUnavailable() {
        FileTaskStore tasks = mock(FileTaskStore.class);
        ZipTaskArtifactStore artifacts = mock(ZipTaskArtifactStore.class);
        UUID artifactId = UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86");
        when(artifacts.findReadyArtifact(17L, FIRST_TASK_ID, artifactId, NOW))
            .thenReturn(Optional.empty());
        FileTaskApplicationService service = service(tasks, artifacts);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            service.issueZipDownloadTicket(17L, FIRST_TASK_ID, artifactId, 29L)
        ).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_ZIP_NOT_READY"));

        verify(artifacts, never()).issueDownloadTicket(
            any(Long.class), any(UUID.class), any(UUID.class), any(),
            any(Long.class), any(Instant.class), any(Instant.class)
        );
    }

    private static TaskItemInput fileItem() {
        return new TaskItemInput(
            1,
            ResourceType.FILE,
            71L,
            null,
            81L,
            "a".repeat(64),
            1024L,
            "drawings/a.pdf",
            4L
        );
    }

    private static TaskItemSnapshot itemSnapshot() {
        return new TaskItemSnapshot(
            92L,
            17L,
            91L,
            1,
            ResourceType.FILE,
            71L,
            null,
            81L,
            "a".repeat(64),
            1024L,
            "drawings/a.pdf",
            4L,
            FileTaskStore.ItemState.PENDING,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            0L,
            null,
            null,
            NOW,
            NOW
        );
    }

    private static FileTaskApplicationService service(
        FileTaskStore tasks,
        ZipTaskArtifactStore artifacts
    ) {
        return new FileTaskApplicationService(
            tasks,
            artifacts,
            Clock.fixed(NOW, ZoneOffset.UTC),
            () -> FIRST_TASK_ID,
            bytes -> "ticket-value"
        );
    }

    private static TaskSnapshot snapshot(CreateTask task) {
        return new TaskSnapshot(
            91L,
            task.taskUuid(),
            task.projectId(),
            task.taskType(),
            task.idempotencyKey(),
            task.requestHash(),
            task.requestedBy(),
            TaskState.PENDING,
            0L,
            task.items().size(),
            0L,
            null,
            0L,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            task.expiresAt(),
            task.requestedAt(),
            null,
            null,
            task.requestedAt(),
            task.requestedAt()
        );
    }
}
