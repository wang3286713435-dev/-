package com.zhuoyu.delivery.datasteward.filetask;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.CreateTask;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ResourceType;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemInput;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FileTaskStoreTest {

    @Test
    void batchTasksPersistReplayableItemsWithoutAWorkerExpiry() {
        Instant requestedAt = Instant.parse("2026-08-16T02:00:00Z");

        assertThatCode(() -> new CreateTask(
            UUID.fromString("40b6c98f-7a8b-44f0-b302-46663d108179"),
            17L,
            TaskType.BATCH,
            "batch-request-1",
            "c".repeat(64),
            29L,
            requestedAt,
            null,
            List.of(fileItem())
        )).doesNotThrowAnyException();

        assertThatThrownBy(() -> new CreateTask(
            UUID.fromString("40b6c98f-7a8b-44f0-b302-46663d108179"),
            17L,
            TaskType.BATCH,
            "batch-request-1",
            "c".repeat(64),
            29L,
            requestedAt,
            requestedAt.plusSeconds(24 * 60 * 60),
            List.of(fileItem())
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("BATCH tasks must not set expiresAt");
    }

    @Test
    void zipTasksRequireAnExactTwentyFourHourExpiry() {
        Instant requestedAt = Instant.parse("2026-08-16T02:00:00Z");

        assertThatThrownBy(() -> new CreateTask(
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            17L,
            TaskType.ZIP,
            "zip-request-1",
            "a".repeat(64),
            29L,
            requestedAt,
            requestedAt.plusSeconds(23 * 60 * 60),
            List.of(fileItem())
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("24 hours");
    }

    private static TaskItemInput fileItem() {
        return new TaskItemInput(
            1,
            ResourceType.FILE,
            101L,
            null,
            201L,
            "b".repeat(64),
            4096L,
            "deliverables/model.ifc",
            3L
        );
    }
}
