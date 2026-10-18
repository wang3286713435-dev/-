package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskRepository;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.CreateTask;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ResourceType;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemInput;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskLease;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactRepository;
import com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.ArtifactInput;
import com.zhuoyu.delivery.datasteward.stagedupload.ResumableUploadPolicy;
import com.zhuoyu.delivery.datasteward.stagedupload.ResumableUploadSessionRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class CollaborationFileBackgroundTasksV98MysqlIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-08-16T02:00:00Z");

    @Test
    @EnabledIfEnvironmentVariable(named = "COLLAB_FILE_M2_V98_FRESH_URL", matches = ".+")
    void freshMysql84V1ToV98SupportsTheRealRepositoryLifecycle() throws Exception {
        MysqlFixture fixture = fixture("COLLAB_FILE_M2_V98_FRESH_URL");
        migrate(fixture, "98");
        JdbcTemplate jdbc = fixture.jdbc();

        assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.4.");
        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("98");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name LIKE 'data_collaboration_file_task%'
              AND LOWER(column_name) IN (
                  'bucket', 'object_key', 'storage_uri', 'provider_path', 'nas_path'
              )
            """)).isZero();

        long projectId = requiredLong(jdbc,
            "SELECT id FROM core_projects ORDER BY id LIMIT 1");
        long userId = requiredLong(jdbc,
            "SELECT id FROM core_users ORDER BY id LIMIT 1");
        long directoryId = requiredLong(jdbc, """
            SELECT id FROM data_nas_directory_records
            WHERE project_id = ? ORDER BY id LIMIT 1
            """, projectId);
        long directoryRowVersion = requiredLong(jdbc, """
            SELECT row_version FROM data_nas_directory_records WHERE id = ?
            """, directoryId);
        verifyVersionUploadIntent(
            fixture, jdbc, projectId, userId, directoryId
        );
        long storageObjectId = insertStorageObject(jdbc, "lifecycle");
        FileTaskRepository tasks = fixture.tasks();
        ZipTaskArtifactRepository artifacts = fixture.artifacts();
        TransactionTemplate transactions = fixture.transactions();

        UUID taskUuid = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        UUID artifactUuid = UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86");
        CreateTask request = zipTask(
            taskUuid, projectId, userId, directoryId, directoryRowVersion,
            "zip-lifecycle", "a".repeat(64)
        );
        TaskSnapshot created = transactions.execute(status -> tasks.createOrFind(request));
        assertThat(created).isNotNull();
        assertThat(tasks.items(projectId, taskUuid)).hasSize(1);

        CountDownLatch start = new CountDownLatch(1);
        List<Optional<TaskLease>> claims;
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<Optional<TaskLease>>> futures = List.of(
                executor.submit(() -> claim(
                    tasks, transactions, start, "zip-worker-1", "b".repeat(64)
                )),
                executor.submit(() -> claim(
                    tasks, transactions, start, "zip-worker-2", "c".repeat(64)
                ))
            );
            start.countDown();
            claims = futures.stream().map(CollaborationFileBackgroundTasksV98MysqlIntegrationTest::get)
                .toList();
        }
        assertThat(claims).filteredOn(Optional::isPresent).hasSize(1);
        TaskLease lease = claims.stream().flatMap(Optional::stream).findFirst().orElseThrow();

        tasks.startItem(lease, 1, NOW.plusSeconds(1));
        ItemResult appliedResult = new ItemResult(
            null, directoryId, null, null, null
        );
        tasks.recordAppliedEffect(
            lease,
            1,
            appliedResult,
            NOW.plusSeconds(2)
        );
        assertThat(tasks.items(projectId, taskUuid).getFirst().state())
            .isEqualTo(ItemState.RUNNING);
        assertThat(tasks.items(projectId, taskUuid).getFirst().resultDirectoryId())
            .isEqualTo(directoryId);
        tasks.succeedItem(lease, 1, appliedResult, NOW.plusSeconds(2));
        tasks.updateProgress(lease, 1L, 1L, NOW.plusSeconds(3));
        artifacts.registerReadyArtifact(lease, new ArtifactInput(
            artifactUuid,
            storageObjectId,
            null,
            "d".repeat(64),
            8192L,
            NOW.plusSeconds(4),
            request.expiresAt()
        ));
        tasks.succeed(lease, new TaskResult(storageObjectId, null), NOW.plusSeconds(5));

        assertThat(tasks.find(projectId, taskUuid)).get()
            .extracting(TaskSnapshot::state)
            .isEqualTo(TaskState.SUCCEEDED);
        assertThat(artifacts.findReadyArtifact(
            projectId, taskUuid, artifactUuid, NOW.plusSeconds(6)
        )).isPresent();
        assertThat(artifacts.findReadyArtifact(
            projectId, taskUuid, NOW.plusSeconds(6)
        )).get().extracting(grant -> grant.artifactUuid()).isEqualTo(artifactUuid);

        artifacts.issueDownloadTicket(
            projectId, taskUuid, artifactUuid, "e".repeat(64), userId,
            NOW.plusSeconds(7), NOW.plusSeconds(67)
        );
        assertThat(artifacts.consumeDownloadTicket(
            "e".repeat(64), userId, NOW.plusSeconds(8)
        )).isPresent();
        assertThat(artifacts.consumeDownloadTicket(
            "e".repeat(64), userId, NOW.plusSeconds(9)
        )).isPresent();

        artifacts.issueDownloadTicket(
            projectId, taskUuid, artifactUuid, "f".repeat(64), userId,
            NOW.plusSeconds(10), NOW.plusSeconds(70)
        );
        assertThat(artifacts.revokeDownloadTickets(
            projectId, taskUuid, NOW.plusSeconds(11)
        )).isEqualTo(2);
        assertThat(artifacts.consumeDownloadTicket(
            "f".repeat(64), userId, NOW.plusSeconds(12)
        )).isEmpty();

        artifacts.issueDownloadTicket(
            projectId, taskUuid, artifactUuid, "1".repeat(64), userId,
            NOW.plusSeconds(13), NOW.plusSeconds(73)
        );
        int expiredTickets = transactions.execute(status -> artifacts.expireDownloadTickets(
            NOW.plusSeconds(74), 25
        ));
        assertThat(expiredTickets).isEqualTo(1);
        assertThat(artifacts.consumeDownloadTicket(
            "1".repeat(64), userId, NOW.plusSeconds(75)
        )).isEmpty();

        int expiredTasks = transactions.execute(status -> tasks.expireDueTasks(
            request.expiresAt(), 25
        ));
        assertThat(expiredTasks).isEqualTo(1);
        var cleanup = artifacts.listExpiredCleanupCandidates(request.expiresAt(), 25);
        assertThat(cleanup).hasSize(1);
        artifacts.markCleanupPending(
            projectId, taskUuid, artifactUuid, cleanup.getFirst().rowVersion(), request.expiresAt()
        );
        artifacts.markCleaned(
            projectId, taskUuid, artifactUuid, cleanup.getFirst().rowVersion() + 1L,
            request.expiresAt().plusSeconds(1)
        );
        assertThat(artifacts.findReadyArtifact(
            projectId, taskUuid, artifactUuid, request.expiresAt().plusSeconds(1)
        )).isEmpty();

        verifyDuplicateKeyIdempotencyConflict(
            tasks, transactions, jdbc, projectId, userId, directoryId, directoryRowVersion
        );
        verifyCancellationCascade(
            tasks, artifacts, transactions, jdbc, projectId, userId,
            directoryId, directoryRowVersion
        );
        verifyBatchReplay(
            tasks, transactions, jdbc, projectId, userId, directoryId, directoryRowVersion
        );
    }

    private static void verifyVersionUploadIntent(
        MysqlFixture fixture,
        JdbcTemplate jdbc,
        long projectId,
        long userId,
        long directoryId
    ) {
        jdbc.update("""
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, logical_path, logical_directory_id, storage_provider,
                storage_key, checksum, row_version, process_status, review_status,
                created_by
            ) VALUES (?, 'v98-version.pdf', 'DOCUMENT', 'application/pdf', 1024,
                'nas://v98/version.pdf', 'v98-version.pdf', ?, 'NAS',
                'v98-version.pdf', ?, 3, 'AVAILABLE', 'APPROVED', ?)
            """, projectId, directoryId, "7".repeat(64), userId);
        long fileId = requiredLong(jdbc, """
            SELECT id FROM data_file_resources
            WHERE project_id = ? AND storage_uri = 'nas://v98/version.pdf'
            """, projectId);
        ResumableUploadSessionRepository uploads = new ResumableUploadSessionRepository(
            new NamedParameterJdbcTemplate(fixture.dataSource())
        );
        String sessionId = "e359ce84-233d-409c-83aa-1b4ab97e8968";
        uploads.createOrFind(new ResumableUploadSessionRepository.CreateSession(
            sessionId,
            projectId,
            userId,
            "v98-version-intent",
            "8".repeat(64),
            1,
            1024L,
            NOW.plusSeconds(3600),
            List.of(new ResumableUploadSessionRepository.CreateEntry(
                directoryId,
                null,
                "v98-version.pdf",
                "application/pdf",
                1024L,
                "7".repeat(64),
                new ResumableUploadPolicy().plan(1024L)
            ))
        ));
        uploads.bindVersionTarget(projectId, userId, sessionId, 1, fileId, 3L);
        assertThat(jdbc.queryForObject("""
            SELECT upload_intent FROM data_file_upload_entries
            WHERE session_id = ? AND entry_ordinal = 1
            """, String.class, sessionId)).isEqualTo("CREATE_REVISION");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "COLLAB_FILE_M2_V98_UPGRADE_URL", matches = ".+")
    void populatedV97ToV98PreservesRowsRevokesLegacyTicketsAndBackfillsSafely() {
        MysqlFixture fixture = fixture("COLLAB_FILE_M2_V98_UPGRADE_URL");
        migrate(fixture, "97");
        JdbcTemplate jdbc = fixture.jdbc();
        UpgradeSeed seed = seedV97(jdbc);

        migrate(fixture, "98");

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("98");
        assertThat(jdbc.queryForObject("""
            SELECT status FROM collab_asset_access_sessions WHERE id = ?
            """, String.class, seed.accessSessionId())).isEqualTo("REVOKED");
        assertThat(jdbc.queryForObject("""
            SELECT revoked_at IS NOT NULL FROM collab_asset_access_sessions WHERE id = ?
            """, Boolean.class, seed.accessSessionId())).isTrue();
        assertThat(jdbc.queryForObject("""
            SELECT selection_mode FROM collab_asset_access_sessions WHERE id = ?
            """, String.class, seed.accessSessionId())).isEqualTo("FIXED_REVISION");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM collab_asset_access_sessions
            WHERE id = ? AND status = 'ACTIVE'
            """, seed.accessSessionId())).isZero();
        assertThat(requiredLong(jdbc, """
            SELECT current_revision_epoch FROM data_file_resources WHERE id = ?
            """, seed.fileId())).isZero();
        assertThat(requiredLong(jdbc, """
            SELECT lifecycle_epoch FROM data_file_resources WHERE id = ?
            """, seed.fileId())).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT upload_intent FROM data_file_upload_entries WHERE id = ?
            """, String.class, seed.uploadEntryId())).isEqualTo("CREATE_REVISION");
        assertThat(requiredLong(jdbc, """
            SELECT expected_target_file_row_version
            FROM data_file_upload_entries WHERE id = ?
            """, seed.uploadEntryId())).isEqualTo(7L);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM data_asset_events
            WHERE id = ? AND event_idempotency_key IS NULL
            """, seed.eventId())).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_role_permissions grant_row
            JOIN collab_roles role
              ON role.project_id = grant_row.project_id
             AND role.id = grant_row.role_id
            WHERE role.project_id = ?
              AND role.code = 'PROJECT_OWNER'
              AND grant_row.module_code = 'FILE'
              AND grant_row.action_code IN ('SWITCH_CURRENT', 'ZIP')
              AND grant_row.data_scope = 'PROJECT'
            """, seed.projectId())).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_role_permissions grant_row
            JOIN collab_roles role
              ON role.project_id = grant_row.project_id
             AND role.id = grant_row.role_id
            WHERE role.project_id = ?
              AND role.code IN ('OBSERVER', 'EXTERNAL_PARTICIPANT')
              AND grant_row.module_code = 'FILE'
              AND grant_row.action_code IN ('SWITCH_CURRENT', 'ZIP')
            """, seed.projectId())).isZero();

        jdbc.update("""
            INSERT INTO data_asset_events (
                event_type, project_id, aggregate_type, aggregate_id,
                action_code, source_type, event_idempotency_key
            ) VALUES ('FILE', ?, 'FILE_RESOURCE', ?, 'update', 'API', ?)
            """, seed.projectId(), Long.toString(seed.fileId()), "event-exact-1");
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_asset_events (
                event_type, project_id, aggregate_type, aggregate_id,
                action_code, source_type, event_idempotency_key
            ) VALUES ('FILE', ?, 'FILE_RESOURCE', ?, 'update', 'API', ?)
            """, seed.projectId(), Long.toString(seed.fileId()), "event-exact-1"))
            .isInstanceOf(DuplicateKeyException.class);
        jdbc.update("""
            INSERT INTO data_asset_events (
                event_type, project_id, aggregate_type, aggregate_id,
                action_code, source_type, event_idempotency_key
            ) VALUES ('FILE', ?, 'FILE_RESOURCE', ?, 'legacy', 'API', NULL)
            """, seed.projectId(), Long.toString(seed.fileId()));
    }

    private static void verifyDuplicateKeyIdempotencyConflict(
        FileTaskRepository tasks,
        TransactionTemplate transactions,
        JdbcTemplate jdbc,
        long projectId,
        long userId,
        long directoryId,
        long directoryRowVersion
    ) throws Exception {
        CreateTask first = directoryTask(
            UUID.fromString("f7e8a3a7-29c5-4e92-ad9c-8944dba1a703"),
            projectId, userId, directoryId, directoryRowVersion,
            "copy-race", "2".repeat(64), TaskType.DIRECTORY_COPY
        );
        CreateTask second = directoryTask(
            UUID.fromString("b623c79b-1da7-4937-97bc-7e7fbd7540df"),
            projectId, userId, directoryId, directoryRowVersion,
            "copy-race", "3".repeat(64), TaskType.DIRECTORY_COPY
        );
        CountDownLatch start = new CountDownLatch(1);
        List<CreateAttempt> attempts;
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<CreateAttempt>> futures = List.of(
                executor.submit(() -> create(tasks, transactions, first, start)),
                executor.submit(() -> create(tasks, transactions, second, start))
            );
            start.countDown();
            attempts = futures.stream().map(CollaborationFileBackgroundTasksV98MysqlIntegrationTest::get)
                .toList();
        }

        assertThat(attempts).filteredOn(attempt -> attempt.snapshot() != null).hasSize(1);
        assertThat(attempts).filteredOn(attempt -> "FILE_TASK_IDEMPOTENCY_CONFLICT".equals(
            attempt.errorCode()
        )).hasSize(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM data_collaboration_file_tasks
            WHERE project_id = ? AND task_type = 'DIRECTORY_COPY'
              AND idempotency_key = 'copy-race'
            """, projectId)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM data_collaboration_file_task_items item
            JOIN data_collaboration_file_tasks task ON task.id = item.task_id
            WHERE task.project_id = ? AND task.idempotency_key = 'copy-race'
            """, projectId)).isEqualTo(1);
    }

    private static void verifyCancellationCascade(
        FileTaskRepository tasks,
        ZipTaskArtifactRepository artifacts,
        TransactionTemplate transactions,
        JdbcTemplate jdbc,
        long projectId,
        long userId,
        long directoryId,
        long directoryRowVersion
    ) {
        UUID taskUuid = UUID.fromString("fba52e3a-d4e8-47dc-adbd-9ce45efb42f7");
        UUID artifactUuid = UUID.fromString("9a172228-7c4c-418f-b197-deb81cfd0a4f");
        CreateTask request = zipTask(
            taskUuid, projectId, userId, directoryId, directoryRowVersion,
            "zip-cancel", "4".repeat(64)
        );
        transactions.execute(status -> tasks.createOrFind(request));
        TaskLease lease = transactions.execute(status -> tasks.claimNext(
            TaskType.ZIP,
            "zip-worker-cancel",
            "5".repeat(64),
            NOW.plusSeconds(100),
            NOW.plusSeconds(300)
        )).orElseThrow();
        long storageObjectId = insertStorageObject(jdbc, "cancel");
        artifacts.registerReadyArtifact(lease, new ArtifactInput(
            artifactUuid,
            storageObjectId,
            null,
            "6".repeat(64),
            4096L,
            NOW.plusSeconds(101),
            request.expiresAt()
        ));
        jdbc.update("""
            INSERT INTO data_collaboration_file_task_download_tickets (
                ticket_digest, project_id, task_id, artifact_id, issued_to,
                state, issued_at, expires_at
            )
            SELECT REPEAT('7', 64), task.project_id, task.id, artifact.id, ?,
                   'ACTIVE', ?, ?
            FROM data_collaboration_file_tasks task
            JOIN data_collaboration_file_task_artifacts artifact
              ON artifact.project_id = task.project_id AND artifact.task_id = task.id
            WHERE task.project_id = ? AND task.task_uuid = ?
            """,
            userId,
            java.sql.Timestamp.from(NOW.plusSeconds(102)),
            java.sql.Timestamp.from(NOW.plusSeconds(302)),
            projectId,
            taskUuid.toString()
        );

        transactions.executeWithoutResult(status -> tasks.cancel(
            projectId, taskUuid, lease.rowVersion(), NOW.plusSeconds(103)
        ));

        assertThat(jdbc.queryForObject("""
            SELECT item.state FROM data_collaboration_file_task_items item
            JOIN data_collaboration_file_tasks task ON task.id = item.task_id
            WHERE task.task_uuid = ?
            """, String.class, taskUuid.toString())).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("""
            SELECT state FROM data_collaboration_file_task_artifacts
            WHERE artifact_uuid = ?
            """, String.class, artifactUuid.toString())).isEqualTo("CLEANUP_PENDING");
        assertThat(jdbc.queryForObject("""
            SELECT state FROM data_collaboration_file_task_download_tickets
            WHERE ticket_digest = REPEAT('7', 64)
            """, String.class)).isEqualTo("REVOKED");
        assertThat(artifacts.listExpiredCleanupCandidates(
            NOW.plusSeconds(104), 25
        )).extracting(candidate -> candidate.artifactUuid()).contains(artifactUuid);
    }

    private static void verifyBatchReplay(
        FileTaskRepository tasks,
        TransactionTemplate transactions,
        JdbcTemplate jdbc,
        long projectId,
        long userId,
        long directoryId,
        long directoryRowVersion
    ) {
        UUID taskUuid = UUID.fromString("f7a80404-7de7-4ca4-a717-97ef5a3868ee");
        CreateTask batch = directoryTask(
            taskUuid,
            projectId,
            userId,
            directoryId,
            directoryRowVersion,
            "batch-replay",
            "8".repeat(64),
            TaskType.BATCH
        );
        TaskSnapshot created = transactions.execute(status -> tasks.createOrFind(batch));
        jdbc.update("""
            UPDATE data_collaboration_file_task_items item
            JOIN data_collaboration_file_tasks task ON task.id = item.task_id
               SET item.state = 'FAILED',
                   item.error_code = 'ROW_VERSION_CONFLICT',
                   item.error_message = 'The item changed before the batch command.',
                   item.completed_at = ?,
                   item.row_version = item.row_version + 1
             WHERE task.project_id = ? AND task.task_uuid = ? AND item.ordinal = 1
            """, java.sql.Timestamp.from(NOW.plusSeconds(200)), projectId, taskUuid.toString());

        TaskSnapshot replay = transactions.execute(status -> tasks.createOrFind(batch));
        assertThat(replay.databaseId()).isEqualTo(created.databaseId());
        assertThat(tasks.items(projectId, taskUuid)).singleElement().satisfies(item -> {
            assertThat(item.state()).isEqualTo(ItemState.FAILED);
            assertThat(item.errorCode()).isEqualTo("ROW_VERSION_CONFLICT");
            assertThat(item.errorMessage()).contains("batch command");
        });
        Optional<TaskLease> claimed = tasks.claimNext(
            TaskType.BATCH,
            "batch-worker",
            "9".repeat(64),
            NOW.plusSeconds(201),
            NOW.plusSeconds(301)
        );
        assertThat(claimed).isPresent();
        assertThat(claimed.orElseThrow().taskUuid()).isEqualTo(taskUuid);
        assertThat(tasks.claimNext(
            TaskType.BATCH,
            "batch-worker-2",
            "a".repeat(64),
            NOW.plusSeconds(202),
            NOW.plusSeconds(302)
        )).isEmpty();
    }

    private static UpgradeSeed seedV97(JdbcTemplate jdbc) {
        long projectId = requiredLong(jdbc,
            "SELECT id FROM core_projects ORDER BY id LIMIT 1");
        long userId = requiredLong(jdbc,
            "SELECT id FROM core_users ORDER BY id LIMIT 1");
        long directoryId = requiredLong(jdbc, """
            SELECT id FROM data_nas_directory_records
            WHERE project_id = ? ORDER BY id LIMIT 1
            """, projectId);
        insertRole(jdbc, projectId, "PROJECT_OWNER", "SYSTEM", "ACTIVE", userId);
        insertRole(jdbc, projectId, "OBSERVER", "SYSTEM", "ACTIVE", userId);
        insertRole(jdbc, projectId, "EXTERNAL_PARTICIPANT", "SYSTEM", "ACTIVE", userId);
        jdbc.update("""
            INSERT INTO collab_project_members (
                public_id, project_id, user_id, member_type, status, auth_version
            ) VALUES (?, ?, ?, 'INTERNAL', 'ACTIVE', 1)
            """, "member-v98-upgrade", projectId, userId);
        long memberId = requiredLong(jdbc, """
            SELECT id FROM collab_project_members WHERE project_id = ? AND user_id = ?
            """, projectId, userId);
        jdbc.update("""
            INSERT INTO collab_workspace_sessions (
                token_hash, user_id, account_auth_version, audience,
                project_id, member_id, member_auth_version, status, expires_at
            ) VALUES (?, ?, 1, 'COLLAB', ?, ?, 1, 'ACTIVE', ?)
            """,
            "w".repeat(43),
            userId,
            projectId,
            memberId,
            java.sql.Timestamp.from(NOW.plusSeconds(48 * 60 * 60))
        );
        long workspaceId = requiredLong(jdbc, """
            SELECT id FROM collab_workspace_sessions WHERE token_hash = ?
            """, "w".repeat(43));
        jdbc.update("""
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, logical_path, logical_directory_id, storage_provider,
                storage_key, checksum, row_version, process_status, review_status,
                created_by
            ) VALUES (?, 'legacy-ticket.pdf', 'DOCUMENT', 'application/pdf', 1024,
                'nas://v98-upgrade/legacy-ticket.pdf', 'legacy-ticket.pdf', ?, 'NAS',
                'legacy-ticket.pdf', ?, 7, 'AVAILABLE', 'APPROVED', ?)
            """, projectId, directoryId, "a".repeat(64), userId);
        long fileId = requiredLong(jdbc, """
            SELECT id FROM data_file_resources
            WHERE project_id = ? AND storage_uri = 'nas://v98-upgrade/legacy-ticket.pdf'
            """, projectId);
        jdbc.update("""
            INSERT INTO data_file_revisions (
                project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type, size_bytes,
                checksum, status, uploaded_by, processed_at
            ) VALUES (?, ?, 1, 'V1', ?, 'legacy-ticket.pdf', 'application/pdf',
                1024, ?, 'READY', ?, ?)
            """,
            projectId,
            fileId,
            "v98-upgrade-revision",
            "a".repeat(64),
            userId,
            java.sql.Timestamp.from(NOW)
        );
        long revisionId = requiredLong(jdbc, """
            SELECT id FROM data_file_revisions WHERE source_upload_session_id = ?
            """, "v98-upgrade-revision");
        jdbc.update("UPDATE data_file_resources SET current_revision_id = ? WHERE id = ?",
            revisionId, fileId);
        jdbc.update("""
            INSERT INTO collab_asset_access_sessions (
                handle_hash, workspace_session_id, user_id, project_id, member_id,
                member_auth_version, action_code, revision_id, revision_checksum,
                status, expires_at
            ) VALUES (?, ?, ?, ?, ?, 1, 'DOWNLOAD', ?, ?, 'ACTIVE', ?)
            """,
            "h".repeat(43),
            workspaceId,
            userId,
            projectId,
            memberId,
            revisionId,
            "a".repeat(64),
            java.sql.Timestamp.from(NOW.plusSeconds(60 * 60))
        );
        long accessSessionId = requiredLong(jdbc, """
            SELECT id FROM collab_asset_access_sessions WHERE handle_hash = ?
            """, "h".repeat(43));
        jdbc.update("""
            INSERT INTO data_asset_events (
                event_type, project_id, aggregate_type, aggregate_id,
                action_code, operator_id, source_type, summary
            ) VALUES ('FILE', ?, 'FILE_RESOURCE', ?, 'legacy', ?, 'API', 'legacy event')
            """, projectId, Long.toString(fileId), userId);
        long eventId = requiredLong(jdbc,
            "SELECT id FROM data_asset_events WHERE summary = 'legacy event'");
        String uploadSessionId = "e359ce84-233d-409c-83aa-1b4ab97e8967";
        jdbc.update("""
            INSERT INTO data_file_upload_sessions (
                id, project_id, user_id, idempotency_key, request_digest,
                status, expected_entry_count, declared_total_size_bytes, expires_at
            ) VALUES (?, ?, ?, 'v98-upgrade-upload', ?, 'PREPARED', 1, 1024, ?)
            """,
            uploadSessionId,
            projectId,
            userId,
            "b".repeat(64),
            java.sql.Timestamp.from(NOW.plusSeconds(60 * 60))
        );
        jdbc.update("""
            INSERT INTO data_file_upload_entries (
                session_id, entry_ordinal, target_directory_id, original_name,
                declared_content_type, declared_size_bytes, declared_checksum,
                chunk_size_bytes, part_count, conflict_action, state, target_file_id
            ) VALUES (?, 1, ?, 'legacy-ticket.pdf', 'application/pdf', 1024, ?,
                1024, 1, 'OVERWRITE', 'WAITING_FOR_CONFLICT', ?)
            """, uploadSessionId, directoryId, "c".repeat(64), fileId);
        long uploadEntryId = requiredLong(jdbc, """
            SELECT id FROM data_file_upload_entries WHERE session_id = ? AND entry_ordinal = 1
            """, uploadSessionId);
        return new UpgradeSeed(
            projectId, fileId, accessSessionId, eventId, uploadEntryId
        );
    }

    private static void insertRole(
        JdbcTemplate jdbc,
        long projectId,
        String code,
        String roleType,
        String status,
        long userId
    ) {
        jdbc.update("""
            INSERT INTO collab_roles (
                project_id, code, name, description,
                role_type, status, created_by
            ) VALUES (?, ?, ?, 'V98 isolated fixture', ?, ?, ?)
            """, projectId, code, code, roleType, status, userId);
    }

    private static CreateTask zipTask(
        UUID taskUuid,
        long projectId,
        long userId,
        long directoryId,
        long directoryRowVersion,
        String idempotencyKey,
        String requestHash
    ) {
        return new CreateTask(
            taskUuid,
            projectId,
            TaskType.ZIP,
            idempotencyKey,
            requestHash,
            userId,
            NOW,
            NOW.plusSeconds(24 * 60 * 60),
            List.of(directoryItem(directoryId, directoryRowVersion))
        );
    }

    private static CreateTask directoryTask(
        UUID taskUuid,
        long projectId,
        long userId,
        long directoryId,
        long directoryRowVersion,
        String idempotencyKey,
        String requestHash,
        TaskType taskType
    ) {
        return new CreateTask(
            taskUuid,
            projectId,
            taskType,
            idempotencyKey,
            requestHash,
            userId,
            NOW,
            null,
            List.of(directoryItem(directoryId, directoryRowVersion))
        );
    }

    private static TaskItemInput directoryItem(long directoryId, long rowVersion) {
        return new TaskItemInput(
            1,
            ResourceType.DIRECTORY,
            null,
            directoryId,
            null,
            null,
            null,
            "deliverables",
            rowVersion
        );
    }

    private static Optional<TaskLease> claim(
        FileTaskRepository tasks,
        TransactionTemplate transactions,
        CountDownLatch start,
        String leaseOwner,
        String leaseToken
    ) throws Exception {
        start.await();
        return transactions.execute(status -> tasks.claimNext(
            TaskType.ZIP,
            leaseOwner,
            leaseToken,
            NOW,
            NOW.plusSeconds(600)
        ));
    }

    private static CreateAttempt create(
        FileTaskRepository tasks,
        TransactionTemplate transactions,
        CreateTask request,
        CountDownLatch start
    ) throws Exception {
        start.await();
        try {
            return new CreateAttempt(
                transactions.execute(status -> tasks.createOrFind(request)),
                null
            );
        } catch (BusinessException exception) {
            return new CreateAttempt(null, exception.getCode());
        }
    }

    private static long insertStorageObject(JdbcTemplate jdbc, String suffix) {
        jdbc.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, checksum, size_bytes, storage_state
            ) VALUES ('MINIO', 'v98-test', ?, ?, 8192, 'OBJECT_STORED')
            """, "artifacts/" + suffix + ".zip", suffixDigest(suffix));
        return requiredLong(jdbc, """
            SELECT id FROM data_storage_objects
            WHERE provider = 'MINIO' AND bucket = 'v98-test' AND object_key = ?
            """, "artifacts/" + suffix + ".zip");
    }

    private static String suffixDigest(String suffix) {
        return switch (suffix) {
            case "lifecycle" -> "d".repeat(64);
            case "cancel" -> "6".repeat(64);
            default -> "0".repeat(64);
        };
    }

    private static MysqlFixture fixture(String urlName) {
        return new MysqlFixture(
            required(urlName),
            required("COLLAB_FILE_M2_V98_MYSQL_USERNAME"),
            required("COLLAB_FILE_M2_V98_MYSQL_PASSWORD")
        );
    }

    private static void migrate(MysqlFixture fixture, String target) {
        Flyway.configure()
            .dataSource(fixture.url(), fixture.username(), fixture.password())
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static String latestSuccessfulVersion(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class);
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql, Object... arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments);
        if (value == null) {
            throw new IllegalStateException("Required integration value is missing");
        }
        return value;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private static <T> T get(Future<T> future) {
        try {
            return future.get();
        } catch (Exception exception) {
            throw new IllegalStateException("Concurrent integration operation failed", exception);
        }
    }

    private record CreateAttempt(TaskSnapshot snapshot, String errorCode) {
    }

    private record UpgradeSeed(
        long projectId,
        long fileId,
        long accessSessionId,
        long eventId,
        long uploadEntryId
    ) {
    }

    private record MysqlFixture(String url, String username, String password) {

        DriverManagerDataSource dataSource() {
            return new DriverManagerDataSource(url, username, password);
        }

        JdbcTemplate jdbc() {
            return new JdbcTemplate(dataSource());
        }

        FileTaskRepository tasks() {
            return new FileTaskRepository(new NamedParameterJdbcTemplate(dataSource()));
        }

        ZipTaskArtifactRepository artifacts() {
            return new ZipTaskArtifactRepository(new NamedParameterJdbcTemplate(dataSource()));
        }

        TransactionTemplate transactions() {
            return new TransactionTemplate(new DataSourceTransactionManager(dataSource()));
        }
    }
}
