package com.zhuoyu.delivery.datasteward.filetask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.CreateTask;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ResourceType;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemInput;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskLease;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.dao.DuplicateKeyException;

class FileTaskRepositoryTest {

    @Test
    void batchTasksUseTheSameLeasedClaimFenceAsOtherLongTasks() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of());
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThat(repository.claimNext(
            TaskType.BATCH,
            "batch-worker-1",
            "e".repeat(64),
            Instant.parse("2026-08-16T02:00:00Z"),
            Instant.parse("2026-08-16T02:02:00Z")
        )).isEmpty();
        verify(jdbc).query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class));
    }

    @Test
    void expiryLocksOnlyDueZipTasksBeforeChangingTheirState() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThat(repository.expireDueTasks(
            Instant.parse("2026-08-17T02:00:00Z"),
            25
        )).isZero();

        assertThat(sqlSeen.getFirst())
            .contains("task_type = 'ZIP'")
            .contains("state <> 'EXPIRED'")
            .contains("expires_at <= :now")
            .contains("FOR UPDATE SKIP LOCKED");
    }

    @Test
    void taskAndItemReadsStayInsideOneProject() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        FileTaskRepository repository = new FileTaskRepository(jdbc);
        UUID taskUuid = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");

        assertThat(repository.find(17L, taskUuid)).isEmpty();
        assertThat(repository.items(17L, taskUuid)).isEmpty();

        assertThat(sqlSeen.get(0))
            .contains("project_id = :projectId")
            .contains("task_uuid = :taskUuid");
        assertThat(sqlSeen.get(1))
            .contains("task.project_id = :projectId")
            .contains("task.task_uuid = :taskUuid")
            .contains("ORDER BY item.ordinal");
    }

    @Test
    void itemFailureIsExplicitAndBoundToTheTaskLease() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.failItem(
            lease(),
            1,
            "SOURCE_NOT_OBJECTIFIED",
            "The source item has no immutable object version.",
            Instant.parse("2026-08-16T02:01:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STALE_LEASE"));

        assertThat(sqlSeen.getFirst())
            .contains("item.state = 'FAILED'")
            .contains("item.error_code = :errorCode")
            .contains("task.lease_epoch = :leaseEpoch")
            .contains("task.lease_token = :leaseToken")
            .contains("item.ordinal = :ordinal");
    }

    @Test
    void failurePersistsOnlyBoundedOpaqueErrorDetailsUnderTheLease() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<MapSqlParameterSource> parametersSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                parametersSeen.add(invocation.getArgument(1));
                return 0;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.fail(
            lease(),
            "SOURCE_VERSION_CHANGED",
            "The frozen source revision is no longer available.",
            Instant.parse("2026-08-16T02:01:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STALE_LEASE"));

        assertThat(parametersSeen.getFirst().getValue("failureCode"))
            .isEqualTo("SOURCE_VERSION_CHANGED");
        assertThat(parametersSeen.getFirst().getValue("failureMessage"))
            .isEqualTo("The frozen source revision is no longer available.");
    }

    @Test
    void cancelUsesProjectAndOptimisticVersionAndRevokesTheLease() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.cancel(
            17L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            8L,
            Instant.parse("2026-08-16T02:01:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_VERSION_CONFLICT"));

        assertThat(sqlSeen.getFirst())
            .contains("project_id = :projectId")
            .contains("task_uuid = :taskUuid")
            .contains("row_version = :rowVersion")
            .contains("state IN ('PENDING', 'RUNNING')")
            .contains("lease_owner = NULL")
            .contains("lease_token = NULL");
    }

    @Test
    void successfulCancellationCascadesItemsTicketsAndArtifactState() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 1;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        repository.cancel(
            17L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            8L,
            Instant.parse("2026-08-16T02:01:00Z")
        );

        assertThat(sqlSeen).hasSize(4);
        assertThat(sqlSeen.get(1))
            .contains("data_collaboration_file_task_items")
            .contains("item.state = 'CANCELLED'")
            .contains("item.state IN ('PENDING', 'RUNNING')");
        assertThat(sqlSeen.get(2))
            .contains("data_collaboration_file_task_download_tickets")
            .contains("ticket.state = 'REVOKED'")
            .contains("ticket.state = 'ACTIVE'")
            .contains("ticket.revoked_at = :now");
        assertThat(sqlSeen.get(3))
            .contains("data_collaboration_file_task_artifacts")
            .contains("artifact.state = 'CLEANUP_PENDING'")
            .contains("artifact.state = 'READY'")
            .contains("artifact.cleanup_started_at = :now");
    }

    @Test
    void progressCannotMoveBackwardOrEscapeTheExactLease() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.updateProgress(
            lease(),
            1L,
            2L,
            Instant.parse("2026-08-16T02:01:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STALE_LEASE"));

        assertThat(sqlSeen.getFirst())
            .contains("progress_current <= :progressCurrent")
            .contains(":progressCurrent <= :progressTotal")
            .contains("lease_epoch = :leaseEpoch")
            .contains("lease_token = :leaseToken")
            .contains("lease_expires_at > :now");
    }

    @Test
    void staleLeaseRecoveryLocksOnlyRecoverableRunningTasks() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThat(repository.recoverStaleLeases(
            Instant.parse("2026-08-16T02:05:00Z"),
            25
        )).isZero();

        assertThat(sqlSeen.getFirst())
            .contains("state = 'RUNNING'")
            .contains("lease_expires_at <= :now")
            .contains("expires_at IS NULL OR expires_at > :now")
            .contains("LIMIT :limit")
            .contains("FOR UPDATE SKIP LOCKED");
    }

    @Test
    void itemCompletionMutatesOnlyExecutionStateBehindTheTaskLease() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.succeedItem(
            lease(),
            1,
            new ItemResult(501L, null, 601L, 301L, 401L),
            Instant.parse("2026-08-16T02:01:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STALE_LEASE"));

        String update = sqlSeen.getFirst();
        assertThat(update)
            .contains("JOIN data_collaboration_file_tasks task")
            .contains("item.ordinal = :ordinal")
            .contains("task.lease_epoch = :leaseEpoch")
            .contains("task.lease_token = :leaseToken")
            .contains("item.state = 'SUCCEEDED'")
            .contains("item.result_file_id = :resultFileId")
            .contains("item.result_file_id IS NULL OR item.result_file_id <=> :resultFileId")
            .contains("item.result_directory_id IS NULL OR item.result_directory_id <=> :resultDirectoryId");
        assertThat(update.substring(update.indexOf("SET"), update.indexOf("WHERE")))
            .doesNotContain("source_")
            .doesNotContain("relative_path")
            .doesNotContain("expected_row_version");
    }

    @Test
    void appliedEffectIsPersistedBehindTheLeaseWithoutCompletingTheItem() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.recordAppliedEffect(
            lease(),
            1,
            new ItemResult(501L, null, 601L, 301L, 401L),
            Instant.parse("2026-08-16T02:01:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STALE_LEASE"));

        String update = sqlSeen.getFirst();
        assertThat(update)
            .contains("item.result_file_id = :resultFileId")
            .contains("item.state = 'RUNNING'")
            .contains("item.result_file_id IS NULL")
            .contains("task.lease_epoch = :leaseEpoch")
            .contains("task.lease_token = :leaseToken");
        assertThat(update.substring(update.indexOf("SET"), update.indexOf("WHERE")))
            .doesNotContain("item.state = 'SUCCEEDED'")
            .doesNotContain("item.completed_at");
    }

    @Test
    void successRequiresTheExactLeaseAndClearsAllLeaseIdentity() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.succeed(
            lease(),
            new TaskResult(301L, 401L),
            Instant.parse("2026-08-16T02:01:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STALE_LEASE"));

        assertThat(sqlSeen.getFirst())
            .contains("state = 'SUCCEEDED'")
            .contains("result_storage_object_id = :resultStorageObjectId")
            .contains("result_object_version_id = :resultObjectVersionId")
            .contains("lease_owner = NULL")
            .contains("lease_token = NULL")
            .contains("lease_expires_at = NULL")
            .contains("lease_epoch = :leaseEpoch")
            .contains("lease_expires_at > :now");
    }

    @Test
    void heartbeatRejectsAnythingButTheExactLiveLease() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        FileTaskRepository repository = new FileTaskRepository(jdbc);
        TaskLease lease = new TaskLease(
            91L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            17L,
            TaskType.ZIP,
            "zip-worker-1",
            4L,
            "e".repeat(64),
            8L,
            Instant.parse("2026-08-16T02:02:00Z")
        );

        assertThatThrownBy(() -> repository.heartbeat(
            lease,
            Instant.parse("2026-08-16T02:01:00Z"),
            Instant.parse("2026-08-16T02:03:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STALE_LEASE"));

        assertThat(sqlSeen.getFirst())
            .contains("project_id = :projectId")
            .contains("lease_owner = :leaseOwner")
            .contains("lease_epoch = :leaseEpoch")
            .contains("lease_token = :leaseToken")
            .contains("lease_expires_at > :now")
            .contains("state = 'RUNNING'");
    }

    @Test
    void claimSelectsOnePendingUnexpiredTaskWithSkipLocked() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThat(repository.claimNext(
            TaskType.ZIP,
            "zip-worker-1",
            "e".repeat(64),
            Instant.parse("2026-08-16T02:00:00Z"),
            Instant.parse("2026-08-16T02:02:00Z")
        )).isEmpty();

        assertThat(sqlSeen.getFirst())
            .contains("state = 'PENDING'")
            .contains("task_type = :taskType")
            .contains("expires_at IS NULL OR expires_at > :now")
            .contains("FOR UPDATE SKIP LOCKED");
    }

    @Test
    void conflictingReuseOfAProjectTypeAndIdempotencyKeyFailsClosed() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Instant now = Instant.parse("2026-08-16T02:00:00Z");
        TaskSnapshot existing = new TaskSnapshot(
            91L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            17L,
            TaskType.ZIP,
            "zip-request-1",
            "c".repeat(64),
            29L,
            TaskState.PENDING,
            0L,
            1L,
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
            now.plusSeconds(24 * 60 * 60),
            now,
            null,
            null,
            now,
            now
        );
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenReturn(List.of(existing));
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.createOrFind(zipTask(now, "d".repeat(64))))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("FILE_TASK_IDEMPOTENCY_CONFLICT"));

        verify(jdbc, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void duplicateKeyRaceUsesALockingReadAndReportsIdempotencyConflict() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Instant now = Instant.parse("2026-08-16T02:00:00Z");
        TaskSnapshot winner = new TaskSnapshot(
            91L,
            UUID.fromString("3435e6c8-15f2-4d3d-8ce9-42d40ad9629a"),
            17L,
            TaskType.ZIP,
            "zip-request-1",
            "c".repeat(64),
            29L,
            TaskState.PENDING,
            0L,
            1L,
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
            now.plusSeconds(24 * 60 * 60),
            now,
            null,
            null,
            now,
            now
        );
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return sqlSeen.size() == 1 ? List.of() : List.of(winner);
        });
        when(jdbc.update(
            anyString(),
            any(MapSqlParameterSource.class),
            any(KeyHolder.class),
            any(String[].class)
        )).thenThrow(new DuplicateKeyException("duplicate idempotency key"));
        FileTaskRepository repository = new FileTaskRepository(jdbc);

        assertThatThrownBy(() -> repository.createOrFind(zipTask(now, "d".repeat(64))))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("FILE_TASK_IDEMPOTENCY_CONFLICT"));

        assertThat(sqlSeen).hasSize(2);
        assertThat(sqlSeen.get(0)).doesNotContain("FOR UPDATE");
        assertThat(sqlSeen.get(1)).contains("FOR UPDATE");
    }

    private static CreateTask zipTask(Instant requestedAt, String requestHash) {
        return new CreateTask(
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            17L,
            TaskType.ZIP,
            "zip-request-1",
            requestHash,
            29L,
            requestedAt,
            requestedAt.plusSeconds(24 * 60 * 60),
            List.of(new TaskItemInput(
                1,
                ResourceType.FILE,
                101L,
                null,
                201L,
                "b".repeat(64),
                4096L,
                "deliverables/model.ifc",
                3L
            ))
        );
    }

    private static TaskLease lease() {
        return new TaskLease(
            91L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            17L,
            TaskType.ZIP,
            "zip-worker-1",
            4L,
            "e".repeat(64),
            8L,
            Instant.parse("2026-08-16T02:02:00Z")
        );
    }
}
