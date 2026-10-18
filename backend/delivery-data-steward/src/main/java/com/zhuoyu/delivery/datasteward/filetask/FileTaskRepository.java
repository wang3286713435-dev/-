package com.zhuoyu.delivery.datasteward.filetask;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.CreateTask;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemInput;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskLease;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class FileTaskRepository implements FileTaskStore {

    private static final String TASK_SELECT = """
        SELECT id, task_uuid, project_id, task_type, idempotency_key, request_hash,
               requested_by, state, progress_current, progress_total, row_version,
               lease_owner, lease_epoch, lease_token, lease_expires_at,
               last_heartbeat_at, result_storage_object_id, result_object_version_id,
               failure_code, failure_message, expires_at, requested_at, started_at,
               completed_at, created_at, updated_at, action_code,
               target_directory_id, target_name, expected_target_row_version
          FROM data_collaboration_file_tasks
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public FileTaskRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    @Override
    @Transactional
    public TaskSnapshot createOrFind(CreateTask task) {
        Optional<TaskSnapshot> existing = findByIdempotencyScope(task);
        if (existing.isPresent()) {
            return requireExactRequest(existing.get(), task);
        }

        try {
            KeyHolder keyHolder = new GeneratedKeyHolder();
            jdbcTemplate.update("""
                INSERT INTO data_collaboration_file_tasks (
                    task_uuid, project_id, task_type, idempotency_key, request_hash,
                    requested_by, state, progress_current, progress_total,
                    requested_at, expires_at, action_code, target_directory_id,
                    target_name, expected_target_row_version
                ) VALUES (
                    :taskUuid, :projectId, :taskType, :idempotencyKey, :requestHash,
                    :requestedBy, 'PENDING', 0, :progressTotal,
                    :requestedAt, :expiresAt, :actionCode, :targetDirectoryId,
                    :targetName, :expectedTargetRowVersion
                )
                """, taskParameters(task), keyHolder, new String[] {"id"});
            long taskId = Objects.requireNonNull(keyHolder.getKey(), "task id").longValue();
            for (TaskItemInput item : task.items()) {
                insertItem(taskId, task.projectId(), item);
            }
            return new TaskSnapshot(
                taskId,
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
                task.requestedAt(),
                task.actionCode(),
                task.targetDirectoryId(),
                task.targetName(),
                task.expectedTargetRowVersion()
            );
        } catch (DuplicateKeyException duplicate) {
            return requireExactRequest(
                findByIdempotencyScope(task, true).orElseThrow(() -> duplicate),
                task
            );
        }
    }

    @Override
    public Optional<TaskSnapshot> find(long projectId, java.util.UUID taskUuid) {
        requireProjectTask(projectId, taskUuid);
        List<TaskSnapshot> rows = jdbcTemplate.query(
            TASK_SELECT + """
                 WHERE project_id = :projectId
                   AND task_uuid = :taskUuid
                 LIMIT 2
                """,
            projectTaskParameters(projectId, taskUuid),
            FileTaskRepository::mapTask
        );
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    @Override
    public List<TaskItemSnapshot> items(long projectId, java.util.UUID taskUuid) {
        requireProjectTask(projectId, taskUuid);
        return jdbcTemplate.query("""
            SELECT item.id, item.project_id, item.task_id, item.ordinal,
                   item.resource_type, item.source_file_id, item.source_directory_id,
                   item.source_revision_id, item.source_checksum, item.source_size_bytes,
                   item.relative_path, item.target_relative_path,
                   item.expected_row_version, item.state,
                   item.error_code, item.error_message, item.result_file_id,
                   item.result_directory_id, item.result_revision_id,
                   item.result_storage_object_id, item.result_object_version_id,
                   item.row_version, item.started_at, item.completed_at,
                   item.created_at, item.updated_at
              FROM data_collaboration_file_task_items item
              JOIN data_collaboration_file_tasks task
                ON task.project_id = item.project_id
               AND task.id = item.task_id
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
             ORDER BY item.ordinal
            """, projectTaskParameters(projectId, taskUuid),
            FileTaskRepository::mapItem);
    }

    @Override
    @Transactional
    public Optional<TaskLease> claimNext(
        TaskType taskType,
        String leaseOwner,
        String leaseToken,
        Instant now,
        Instant leaseExpiresAt
    ) {
        Objects.requireNonNull(taskType, "taskType");
        requireLeaseIdentity(leaseOwner, leaseToken);
        requireLeaseWindow(now, leaseExpiresAt);
        List<TaskSnapshot> candidates = jdbcTemplate.query(
            TASK_SELECT + """
                 WHERE task_type = :taskType
                   AND state = 'PENDING'
                   AND (expires_at IS NULL OR expires_at > :now)
                 ORDER BY requested_at, id
                 LIMIT 1
                 FOR UPDATE SKIP LOCKED
                """,
            new MapSqlParameterSource()
                .addValue("taskType", taskType.name())
                .addValue("now", Timestamp.from(now)),
            FileTaskRepository::mapTask
        );
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        TaskSnapshot candidate = candidates.getFirst();
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_tasks
               SET state = 'RUNNING',
                   lease_owner = :leaseOwner,
                   lease_epoch = lease_epoch + 1,
                   lease_token = :leaseToken,
                   lease_expires_at = :leaseExpiresAt,
                   last_heartbeat_at = :now,
                   started_at = COALESCE(started_at, :now),
                   failure_code = NULL,
                   failure_message = NULL,
                   row_version = row_version + 1
             WHERE id = :taskId
               AND project_id = :projectId
               AND state = 'PENDING'
               AND row_version = :rowVersion
               AND (expires_at IS NULL OR expires_at > :now)
            """, new MapSqlParameterSource()
            .addValue("taskId", candidate.databaseId())
            .addValue("projectId", candidate.projectId())
            .addValue("leaseOwner", leaseOwner)
            .addValue("leaseToken", leaseToken)
            .addValue("leaseExpiresAt", Timestamp.from(leaseExpiresAt))
            .addValue("now", Timestamp.from(now))
            .addValue("rowVersion", candidate.rowVersion()));
        if (updated != 1) {
            return Optional.empty();
        }
        return Optional.of(new TaskLease(
            candidate.databaseId(),
            candidate.taskUuid(),
            candidate.projectId(),
            candidate.taskType(),
            leaseOwner,
            candidate.leaseEpoch() + 1L,
            leaseToken,
            candidate.rowVersion() + 1L,
            leaseExpiresAt
        ));
    }

    @Override
    public TaskLease heartbeat(TaskLease lease, Instant now, Instant leaseExpiresAt) {
        Objects.requireNonNull(lease, "lease");
        requireLeaseIdentity(lease.leaseOwner(), lease.leaseToken());
        requireLeaseWindow(now, leaseExpiresAt);
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_tasks
               SET lease_expires_at = :leaseExpiresAt,
                   last_heartbeat_at = :now,
                   row_version = row_version + 1
             WHERE id = :taskId
               AND project_id = :projectId
               AND state = 'RUNNING'
               AND lease_owner = :leaseOwner
               AND lease_epoch = :leaseEpoch
               AND lease_token = :leaseToken
               AND lease_expires_at > :now
               AND (expires_at IS NULL OR expires_at > :now)
            """, leaseParameters(lease)
            .addValue("now", Timestamp.from(now))
            .addValue("leaseExpiresAt", Timestamp.from(leaseExpiresAt)));
        if (updated != 1) {
            throw staleLease();
        }
        return new TaskLease(
            lease.databaseId(),
            lease.taskUuid(),
            lease.projectId(),
            lease.taskType(),
            lease.leaseOwner(),
            lease.leaseEpoch(),
            lease.leaseToken(),
            lease.rowVersion() + 1L,
            leaseExpiresAt
        );
    }

    @Override
    public void succeed(TaskLease lease, TaskResult result, Instant now) {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(now, "now");
        if (lease.taskType() == TaskType.ZIP && result.storageObjectId() == null) {
            throw new IllegalArgumentException("ZIP success requires a storage object result");
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_tasks
               SET state = 'SUCCEEDED',
                   progress_current = progress_total,
                   result_storage_object_id = :resultStorageObjectId,
                   result_object_version_id = :resultObjectVersionId,
                   failure_code = NULL,
                   failure_message = NULL,
                   lease_owner = NULL,
                   lease_token = NULL,
                   lease_expires_at = NULL,
                   last_heartbeat_at = :now,
                   completed_at = :now,
                   row_version = row_version + 1
             WHERE id = :taskId
               AND project_id = :projectId
               AND state = 'RUNNING'
               AND lease_owner = :leaseOwner
               AND lease_epoch = :leaseEpoch
               AND lease_token = :leaseToken
               AND lease_expires_at > :now
               AND (expires_at IS NULL OR expires_at > :now)
            """, leaseParameters(lease)
            .addValue("resultStorageObjectId", result.storageObjectId())
            .addValue("resultObjectVersionId", result.objectVersionId())
            .addValue("now", Timestamp.from(now)));
        if (updated != 1) {
            throw staleLease();
        }
    }

    @Override
    public void fail(TaskLease lease, String errorCode, String errorMessage, Instant now) {
        Objects.requireNonNull(lease, "lease");
        requireError(errorCode, errorMessage);
        Objects.requireNonNull(now, "now");
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_tasks
               SET state = 'FAILED',
                   failure_code = :failureCode,
                   failure_message = :failureMessage,
                   lease_owner = NULL,
                   lease_token = NULL,
                   lease_expires_at = NULL,
                   last_heartbeat_at = :now,
                   completed_at = :now,
                   row_version = row_version + 1
             WHERE id = :taskId
               AND project_id = :projectId
               AND state = 'RUNNING'
               AND lease_owner = :leaseOwner
               AND lease_epoch = :leaseEpoch
               AND lease_token = :leaseToken
               AND lease_expires_at > :now
               AND (expires_at IS NULL OR expires_at > :now)
            """, leaseParameters(lease)
            .addValue("failureCode", errorCode)
            .addValue("failureMessage", errorMessage)
            .addValue("now", Timestamp.from(now)));
        if (updated != 1) {
            throw staleLease();
        }
    }

    @Override
    public void succeedItem(TaskLease lease, int ordinal, ItemResult result, Instant now) {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(now, "now");
        if (ordinal <= 0) {
            throw new IllegalArgumentException("ordinal must be positive");
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_items item
            JOIN data_collaboration_file_tasks task
              ON task.project_id = item.project_id
             AND task.id = item.task_id
               SET item.state = 'SUCCEEDED',
                   item.error_code = NULL,
                   item.error_message = NULL,
                   item.result_file_id = :resultFileId,
                   item.result_directory_id = :resultDirectoryId,
                   item.result_revision_id = :resultRevisionId,
                   item.result_storage_object_id = :resultStorageObjectId,
                   item.result_object_version_id = :resultObjectVersionId,
                   item.completed_at = :now,
                   item.row_version = item.row_version + 1
             WHERE task.id = :taskId
               AND task.project_id = :projectId
               AND task.state = 'RUNNING'
               AND task.lease_owner = :leaseOwner
               AND task.lease_epoch = :leaseEpoch
               AND task.lease_token = :leaseToken
               AND task.lease_expires_at > :now
               AND (task.expires_at IS NULL OR task.expires_at > :now)
               AND item.ordinal = :ordinal
               AND item.state IN ('PENDING', 'RUNNING')
               AND (item.result_file_id IS NULL OR item.result_file_id <=> :resultFileId)
               AND (item.result_directory_id IS NULL OR item.result_directory_id <=> :resultDirectoryId)
               AND (item.result_revision_id IS NULL OR item.result_revision_id <=> :resultRevisionId)
               AND (item.result_storage_object_id IS NULL OR item.result_storage_object_id <=> :resultStorageObjectId)
               AND (item.result_object_version_id IS NULL OR item.result_object_version_id <=> :resultObjectVersionId)
            """, leaseParameters(lease)
            .addValue("ordinal", ordinal)
            .addValue("resultFileId", result.fileId())
            .addValue("resultDirectoryId", result.directoryId())
            .addValue("resultRevisionId", result.revisionId())
            .addValue("resultStorageObjectId", result.storageObjectId())
            .addValue("resultObjectVersionId", result.objectVersionId())
            .addValue("now", Timestamp.from(now)));
        if (updated != 1) {
            throw staleLease();
        }
    }

    @Override
    public void recordAppliedEffect(
        TaskLease lease,
        int ordinal,
        ItemResult result,
        Instant now
    ) {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(result, "result");
        requireOrdinalAndTime(ordinal, now);
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_items item
            JOIN data_collaboration_file_tasks task
              ON task.project_id = item.project_id
             AND task.id = item.task_id
               SET item.result_file_id = :resultFileId,
                   item.result_directory_id = :resultDirectoryId,
                   item.result_revision_id = :resultRevisionId,
                   item.result_storage_object_id = :resultStorageObjectId,
                   item.result_object_version_id = :resultObjectVersionId,
                   item.row_version = item.row_version + 1
             WHERE task.id = :taskId
               AND task.project_id = :projectId
               AND task.state = 'RUNNING'
               AND task.lease_owner = :leaseOwner
               AND task.lease_epoch = :leaseEpoch
               AND task.lease_token = :leaseToken
               AND task.lease_expires_at > :now
               AND (task.expires_at IS NULL OR task.expires_at > :now)
               AND item.ordinal = :ordinal
               AND item.state = 'RUNNING'
               AND item.result_file_id IS NULL
               AND item.result_directory_id IS NULL
               AND item.result_revision_id IS NULL
               AND item.result_storage_object_id IS NULL
               AND item.result_object_version_id IS NULL
            """, leaseParameters(lease)
            .addValue("ordinal", ordinal)
            .addValue("resultFileId", result.fileId())
            .addValue("resultDirectoryId", result.directoryId())
            .addValue("resultRevisionId", result.revisionId())
            .addValue("resultStorageObjectId", result.storageObjectId())
            .addValue("resultObjectVersionId", result.objectVersionId())
            .addValue("now", Timestamp.from(now)));
        if (updated != 1) {
            throw staleLease();
        }
    }

    @Override
    public void startItem(TaskLease lease, int ordinal, Instant now) {
        requireOrdinalAndTime(ordinal, now);
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_items item
            JOIN data_collaboration_file_tasks task
              ON task.project_id = item.project_id
             AND task.id = item.task_id
               SET item.state = 'RUNNING',
                   item.started_at = COALESCE(item.started_at, :now),
                   item.row_version = item.row_version + 1
             WHERE task.id = :taskId
               AND task.project_id = :projectId
               AND task.state = 'RUNNING'
               AND task.lease_owner = :leaseOwner
               AND task.lease_epoch = :leaseEpoch
               AND task.lease_token = :leaseToken
               AND task.lease_expires_at > :now
               AND (task.expires_at IS NULL OR task.expires_at > :now)
               AND item.ordinal = :ordinal
               AND item.state = 'PENDING'
            """, leaseParameters(lease)
            .addValue("ordinal", ordinal)
            .addValue("now", Timestamp.from(now)));
        if (updated != 1) {
            throw staleLease();
        }
    }

    @Override
    public void failItem(
        TaskLease lease,
        int ordinal,
        String errorCode,
        String errorMessage,
        Instant now
    ) {
        requireOrdinalAndTime(ordinal, now);
        requireError(errorCode, errorMessage);
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_items item
            JOIN data_collaboration_file_tasks task
              ON task.project_id = item.project_id
             AND task.id = item.task_id
               SET item.state = 'FAILED',
                   item.error_code = :errorCode,
                   item.error_message = :errorMessage,
                   item.completed_at = :now,
                   item.row_version = item.row_version + 1
             WHERE task.id = :taskId
               AND task.project_id = :projectId
               AND task.state = 'RUNNING'
               AND task.lease_owner = :leaseOwner
               AND task.lease_epoch = :leaseEpoch
               AND task.lease_token = :leaseToken
               AND task.lease_expires_at > :now
               AND (task.expires_at IS NULL OR task.expires_at > :now)
               AND item.ordinal = :ordinal
               AND item.state IN ('PENDING', 'RUNNING')
            """, leaseParameters(lease)
            .addValue("ordinal", ordinal)
            .addValue("errorCode", errorCode)
            .addValue("errorMessage", errorMessage)
            .addValue("now", Timestamp.from(now)));
        if (updated != 1) {
            throw staleLease();
        }
    }

    @Override
    public void updateProgress(
        TaskLease lease,
        long progressCurrent,
        long progressTotal,
        Instant now
    ) {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(now, "now");
        if (progressCurrent < 0L || progressTotal < 0L || progressCurrent > progressTotal) {
            throw new IllegalArgumentException("progress must satisfy 0 <= current <= total");
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_tasks
               SET progress_current = :progressCurrent,
                   last_heartbeat_at = :now,
                   row_version = row_version + 1
             WHERE id = :taskId
               AND project_id = :projectId
               AND state = 'RUNNING'
               AND lease_owner = :leaseOwner
               AND lease_epoch = :leaseEpoch
               AND lease_token = :leaseToken
               AND lease_expires_at > :now
               AND (expires_at IS NULL OR expires_at > :now)
               AND progress_total = :progressTotal
               AND progress_current <= :progressCurrent
               AND :progressCurrent <= :progressTotal
            """, leaseParameters(lease)
            .addValue("progressCurrent", progressCurrent)
            .addValue("progressTotal", progressTotal)
            .addValue("now", Timestamp.from(now)));
        if (updated != 1) {
            throw staleLease();
        }
    }

    @Override
    @Transactional
    public void cancel(long projectId, java.util.UUID taskUuid, long expectedRowVersion, Instant now) {
        if (projectId <= 0L || expectedRowVersion < 0L) {
            throw new IllegalArgumentException("projectId and expectedRowVersion are invalid");
        }
        Objects.requireNonNull(taskUuid, "taskUuid");
        Objects.requireNonNull(now, "now");
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("taskUuid", taskUuid.toString())
            .addValue("rowVersion", expectedRowVersion)
            .addValue("now", Timestamp.from(now));
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_tasks
               SET state = 'CANCELLED',
                   lease_owner = NULL,
                   lease_token = NULL,
                   lease_expires_at = NULL,
                   completed_at = :now,
                   row_version = row_version + 1
             WHERE project_id = :projectId
               AND task_uuid = :taskUuid
               AND row_version = :rowVersion
               AND state IN ('PENDING', 'RUNNING')
            """, parameters);
        if (updated != 1) {
            throw versionConflict();
        }
        jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_items item
            JOIN data_collaboration_file_tasks task
              ON task.project_id = item.project_id
             AND task.id = item.task_id
               SET item.state = 'CANCELLED',
                   item.completed_at = :now,
                   item.row_version = item.row_version + 1
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND item.state IN ('PENDING', 'RUNNING')
            """, parameters);
        jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_download_tickets ticket
            JOIN data_collaboration_file_tasks task
              ON task.project_id = ticket.project_id
             AND task.id = ticket.task_id
               SET ticket.state = 'REVOKED',
                   ticket.revoked_at = :now,
                   ticket.row_version = ticket.row_version + 1
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND ticket.state = 'ACTIVE'
            """, parameters);
        jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_artifacts artifact
            JOIN data_collaboration_file_tasks task
              ON task.project_id = artifact.project_id
             AND task.id = artifact.task_id
               SET artifact.state = 'CLEANUP_PENDING',
                   artifact.cleanup_started_at = :now,
                   artifact.row_version = artifact.row_version + 1
             WHERE task.project_id = :projectId
               AND task.task_uuid = :taskUuid
               AND artifact.state = 'READY'
            """, parameters);
    }

    @Override
    @Transactional
    public int recoverStaleLeases(Instant now, int limit) {
        Objects.requireNonNull(now, "now");
        int safeLimit = Math.max(1, Math.min(limit, 500));
        List<Long> taskIds = jdbcTemplate.query("""
            SELECT id
              FROM data_collaboration_file_tasks
             WHERE state = 'RUNNING'
               AND lease_expires_at <= :now
               AND (expires_at IS NULL OR expires_at > :now)
             ORDER BY lease_expires_at, id
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("limit", safeLimit),
            (row, rowNumber) -> row.getLong("id"));
        if (taskIds.isEmpty()) {
            return 0;
        }
        return jdbcTemplate.update("""
            UPDATE data_collaboration_file_tasks
               SET state = 'PENDING',
                   lease_owner = NULL,
                   lease_token = NULL,
                   lease_expires_at = NULL,
                   recovery_count = recovery_count + 1,
                   row_version = row_version + 1
             WHERE id IN (:taskIds)
               AND state = 'RUNNING'
               AND lease_expires_at <= :now
               AND (expires_at IS NULL OR expires_at > :now)
            """, new MapSqlParameterSource()
            .addValue("taskIds", taskIds)
            .addValue("now", Timestamp.from(now)));
    }

    @Override
    @Transactional
    public int expireDueTasks(Instant now, int limit) {
        Objects.requireNonNull(now, "now");
        int safeLimit = Math.max(1, Math.min(limit, 500));
        List<Long> taskIds = jdbcTemplate.query("""
            SELECT id
              FROM data_collaboration_file_tasks
             WHERE task_type = 'ZIP'
               AND state <> 'EXPIRED'
               AND expires_at <= :now
             ORDER BY expires_at, id
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("limit", safeLimit),
            (row, rowNumber) -> row.getLong("id"));
        if (taskIds.isEmpty()) {
            return 0;
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_collaboration_file_tasks
               SET state = 'EXPIRED',
                   lease_owner = NULL,
                   lease_token = NULL,
                   lease_expires_at = NULL,
                   completed_at = COALESCE(completed_at, :now),
                   row_version = row_version + 1
             WHERE id IN (:taskIds)
               AND task_type = 'ZIP'
               AND state <> 'EXPIRED'
               AND expires_at <= :now
            """, new MapSqlParameterSource()
            .addValue("taskIds", taskIds)
            .addValue("now", Timestamp.from(now)));
        jdbcTemplate.update("""
            UPDATE data_collaboration_file_task_items
               SET state = 'CANCELLED',
                   completed_at = COALESCE(completed_at, :now),
                   row_version = row_version + 1
             WHERE task_id IN (:taskIds)
               AND state IN ('PENDING', 'RUNNING')
            """, new MapSqlParameterSource()
            .addValue("taskIds", taskIds)
            .addValue("now", Timestamp.from(now)));
        return updated;
    }

    private Optional<TaskSnapshot> findByIdempotencyScope(CreateTask task) {
        return findByIdempotencyScope(task, false);
    }

    private Optional<TaskSnapshot> findByIdempotencyScope(CreateTask task, boolean lock) {
        List<TaskSnapshot> rows = jdbcTemplate.query(
            TASK_SELECT + """
                 WHERE project_id = :projectId
                   AND task_type = :taskType
                   AND idempotency_key = :idempotencyKey
                 LIMIT 2
                """ + (lock ? " FOR UPDATE" : ""),
            new MapSqlParameterSource()
                .addValue("projectId", task.projectId())
                .addValue("taskType", task.taskType().name())
                .addValue("idempotencyKey", task.idempotencyKey()),
            FileTaskRepository::mapTask
        );
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    private void insertItem(long taskId, long projectId, TaskItemInput item) {
        jdbcTemplate.update("""
            INSERT INTO data_collaboration_file_task_items (
                project_id, task_id, ordinal, resource_type,
                source_file_id, source_directory_id, source_revision_id,
                source_checksum, source_size_bytes, relative_path, target_relative_path,
                expected_row_version, state
            ) VALUES (
                :projectId, :taskId, :ordinal, :resourceType,
                :sourceFileId, :sourceDirectoryId, :sourceRevisionId,
                :sourceChecksum, :sourceSizeBytes, :relativePath, :targetRelativePath,
                :expectedRowVersion, 'PENDING'
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("taskId", taskId)
            .addValue("ordinal", item.ordinal())
            .addValue("resourceType", item.resourceType().name())
            .addValue("sourceFileId", item.sourceFileId())
            .addValue("sourceDirectoryId", item.sourceDirectoryId())
            .addValue("sourceRevisionId", item.sourceRevisionId())
            .addValue("sourceChecksum", item.sourceChecksum())
            .addValue("sourceSizeBytes", item.sourceSizeBytes())
            .addValue("relativePath", item.relativePath())
            .addValue("targetRelativePath", item.targetRelativePath())
            .addValue("expectedRowVersion", item.expectedRowVersion()));
    }

    private static TaskSnapshot requireExactRequest(TaskSnapshot existing, CreateTask requested) {
        if (!existing.requestHash().equals(requested.requestHash())
            || existing.requestedBy() != requested.requestedBy()) {
            throw new BusinessException(
                "FILE_TASK_IDEMPOTENCY_CONFLICT",
                "The idempotency key is already bound to a different file task request.",
                HttpStatus.CONFLICT
            );
        }
        return existing;
    }

    private static MapSqlParameterSource taskParameters(CreateTask task) {
        return new MapSqlParameterSource()
            .addValue("taskUuid", task.taskUuid().toString())
            .addValue("projectId", task.projectId())
            .addValue("taskType", task.taskType().name())
            .addValue("idempotencyKey", task.idempotencyKey())
            .addValue("requestHash", task.requestHash())
            .addValue("requestedBy", task.requestedBy())
            .addValue("progressTotal", task.items().size())
            .addValue("requestedAt", Timestamp.from(task.requestedAt()))
            .addValue("expiresAt", timestamp(task.expiresAt()))
            .addValue("actionCode", task.actionCode())
            .addValue("targetDirectoryId", task.targetDirectoryId())
            .addValue("targetName", task.targetName())
            .addValue("expectedTargetRowVersion", task.expectedTargetRowVersion());
    }

    private static TaskSnapshot mapTask(ResultSet row, int rowNumber) throws SQLException {
        return new TaskSnapshot(
            row.getLong("id"),
            java.util.UUID.fromString(row.getString("task_uuid")),
            row.getLong("project_id"),
            TaskType.valueOf(row.getString("task_type")),
            row.getString("idempotency_key"),
            row.getString("request_hash"),
            row.getLong("requested_by"),
            TaskState.valueOf(row.getString("state")),
            row.getLong("progress_current"),
            row.getLong("progress_total"),
            row.getLong("row_version"),
            row.getString("lease_owner"),
            row.getLong("lease_epoch"),
            row.getString("lease_token"),
            instant(row, "lease_expires_at"),
            instant(row, "last_heartbeat_at"),
            row.getObject("result_storage_object_id", Long.class),
            row.getObject("result_object_version_id", Long.class),
            row.getString("failure_code"),
            row.getString("failure_message"),
            instant(row, "expires_at"),
            instant(row, "requested_at"),
            instant(row, "started_at"),
            instant(row, "completed_at"),
            instant(row, "created_at"),
            instant(row, "updated_at"),
            row.getString("action_code"),
            row.getObject("target_directory_id", Long.class),
            row.getString("target_name"),
            row.getObject("expected_target_row_version", Long.class)
        );
    }

    private static TaskItemSnapshot mapItem(ResultSet row, int rowNumber) throws SQLException {
        return new TaskItemSnapshot(
            row.getLong("id"),
            row.getLong("project_id"),
            row.getLong("task_id"),
            row.getInt("ordinal"),
            FileTaskStore.ResourceType.valueOf(row.getString("resource_type")),
            row.getObject("source_file_id", Long.class),
            row.getObject("source_directory_id", Long.class),
            row.getObject("source_revision_id", Long.class),
            row.getString("source_checksum"),
            row.getObject("source_size_bytes", Long.class),
            row.getString("relative_path"),
            row.getString("target_relative_path"),
            row.getLong("expected_row_version"),
            ItemState.valueOf(row.getString("state")),
            row.getString("error_code"),
            row.getString("error_message"),
            row.getObject("result_file_id", Long.class),
            row.getObject("result_directory_id", Long.class),
            row.getObject("result_revision_id", Long.class),
            row.getObject("result_storage_object_id", Long.class),
            row.getObject("result_object_version_id", Long.class),
            row.getLong("row_version"),
            instant(row, "started_at"),
            instant(row, "completed_at"),
            instant(row, "created_at"),
            instant(row, "updated_at")
        );
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static MapSqlParameterSource leaseParameters(TaskLease lease) {
        return new MapSqlParameterSource()
            .addValue("taskId", lease.databaseId())
            .addValue("projectId", lease.projectId())
            .addValue("leaseOwner", lease.leaseOwner())
            .addValue("leaseEpoch", lease.leaseEpoch())
            .addValue("leaseToken", lease.leaseToken());
    }

    private static MapSqlParameterSource projectTaskParameters(
        long projectId,
        java.util.UUID taskUuid
    ) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("taskUuid", taskUuid.toString());
    }

    private static BusinessException staleLease() {
        return new BusinessException(
            "FILE_TASK_STALE_LEASE",
            "The file task lease is no longer current.",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException versionConflict() {
        return new BusinessException(
            "FILE_TASK_VERSION_CONFLICT",
            "The file task changed before this operation could be applied.",
            HttpStatus.CONFLICT
        );
    }

    private static void requireLeaseIdentity(String leaseOwner, String leaseToken) {
        if (leaseOwner == null || leaseOwner.isBlank() || leaseOwner.length() > 128) {
            throw new IllegalArgumentException("leaseOwner must contain 1-128 characters");
        }
        if (leaseToken == null || !leaseToken.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("leaseToken must be a lowercase SHA-256 digest");
        }
    }

    private static void requireLeaseWindow(Instant now, Instant leaseExpiresAt) {
        Objects.requireNonNull(now, "now");
        if (leaseExpiresAt == null || !leaseExpiresAt.isAfter(now)) {
            throw new IllegalArgumentException("leaseExpiresAt must be after now");
        }
    }

    private static void requireError(String errorCode, String errorMessage) {
        if (errorCode == null || !errorCode.matches("[A-Z0-9_]{1,64}")) {
            throw new IllegalArgumentException("errorCode must be an opaque uppercase code");
        }
        if (errorMessage == null || errorMessage.isBlank() || errorMessage.length() > 1000) {
            throw new IllegalArgumentException("errorMessage must contain 1-1000 characters");
        }
    }

    private static void requireOrdinalAndTime(int ordinal, Instant now) {
        if (ordinal <= 0) {
            throw new IllegalArgumentException("ordinal must be positive");
        }
        Objects.requireNonNull(now, "now");
    }

    private static void requireProjectTask(long projectId, java.util.UUID taskUuid) {
        if (projectId <= 0L) {
            throw new IllegalArgumentException("projectId must be positive");
        }
        Objects.requireNonNull(taskUuid, "taskUuid");
    }
}
