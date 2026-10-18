package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class BimLwV2V69V70MigrationMysqlIntegrationTest {

    private static final String TARGET_VERSION = "70";
    private static final int EXPECTED_VERSIONED_MIGRATIONS = 67;
    private static final String WORKER_BUILD = "migration-worker-v2";
    private static final String CONVERTER_VERSION = "migration-converter-v2";

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V69_V70_FRESH_URL", matches = ".+")
    void freshV1ToV70CreatesTheGenerationAndPublicationPreparationSchema()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V69_V70_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    MAX(CAST(version AS UNSIGNED)), ':',
                    SUM(success = 1), ':', SUM(success = 0)
                )
                FROM flyway_schema_history
                WHERE version IS NOT NULL
                """)).isEqualTo("70:" + EXPECTED_VERSIONED_MIGRATIONS + ":0");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND (
                    (table_name = 'visualization_bim_lw_jobs'
                     AND column_name = 'target_generation')
                    OR
                    (table_name = 'visualization_bim_lw_ready_pointers'
                     AND column_name = 'current_target_generation')
                  )
                """)).isEqualTo(2);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_attempt_artifact_batches'
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name = 'data_storage_objects'
                  AND index_name = 'idx_storage_object_uri_digest_id'
                  AND column_name IN ('source_uri_digest', 'id')
                """)).isEqualTo(2);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_component_projection_rows'
                  AND column_name IN (
                    'component_name', 'component_category',
                    'component_type', 'floor_name'
                  )
                """)).isEqualTo(4);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V69_V70_UPGRADE_URL", matches = ".+")
    void v68ToV70BackfillsGenerationsSupersedesOnlyOldWorkAndEnforcesBatchBindings()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V69_V70_UPGRADE_URL");
        migrate(url, "68");

        CanonicalFixture fixture;
        long oldJobId;
        long newJobId;
        long oldAttemptId;
        long newAttemptId;
        long artifactSetId;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "v68-upgrade");
            oldJobId = insertV68Job(
                connection, fixture, "old-target", digest("old-target-config")
            );
            newJobId = insertV68Job(
                connection, fixture, "new-target", digest("new-target-config")
            );
            oldAttemptId = insertV68Attempt(
                connection, oldJobId, 1, "RUNNING", "old-active", true
            );
            newAttemptId = insertV68Attempt(
                connection, newJobId, 1, "QUEUED", "new-active", true
            );
            artifactSetId = insertArtifactSet(
                connection, fixture, oldJobId, oldAttemptId, "old-ready"
            );
            insertProjectionRow(connection, fixture, artifactSetId, "ifc-local-1");
            insertVisualPointer(connection, fixture, artifactSetId);
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT GROUP_CONCAT(
                    CONCAT(id, ':', status, ':', target_generation)
                    ORDER BY target_generation SEPARATOR ','
                )
                FROM visualization_bim_lw_jobs
                WHERE id IN (%d, %d)
                """.formatted(oldJobId, newJobId))).isEqualTo(
                    oldJobId + ":SUPERSEDED:1," + newJobId + ":PENDING:2"
                );
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    status, ':', lease_owner IS NULL, ':',
                    lease_expires_at IS NULL, ':', finished_at IS NOT NULL
                )
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                """.formatted(oldAttemptId))).isEqualTo("SUPERSEDED:1:1:1");
            assertThat(queryString(connection, """
                SELECT CONCAT(status, ':', active_job_id)
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                """.formatted(newAttemptId))).isEqualTo("QUEUED:" + newJobId);
            assertThat(queryLong(connection, """
                SELECT current_target_generation
                FROM visualization_bim_lw_ready_pointers
                WHERE current_artifact_set_id = %d
                """.formatted(artifactSetId))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = %d
                  AND component_name IS NULL
                  AND component_category IS NULL
                  AND component_type IS NULL
                  AND floor_name IS NULL
                """.formatted(artifactSetId))).isEqualTo(1);

            String batchDigest = digest("upgrade-batch");
            String batchHandle = "bimbatch_" + batchDigest;
            String attemptHandle = "bimattempt_" + digest("upgrade-attempt");
            String idempotencyKey = "bimcmd_" + digest("upgrade-command");
            insertBatch(
                connection,
                newAttemptId,
                newJobId,
                batchHandle,
                attemptHandle,
                idempotencyKey,
                batchDigest
            );

            assertSqlRejectedBy(connection, batchSql(
                newAttemptId,
                newJobId,
                "bimbatch_" + digest("same-attempt-other-batch"),
                "bimattempt_" + digest("same-attempt-other-handle"),
                "bimcmd_" + digest("same-attempt-other-command"),
                digest("same-attempt-other-batch")
            ), "PRIMARY");

            List<Long> additionalAttempts = List.of(
                insertV68Attempt(
                    connection, newJobId, 2, "FINAL_FAILED", "batch-unique-2", false
                ),
                insertV68Attempt(
                    connection, newJobId, 3, "FINAL_FAILED", "batch-unique-3", false
                ),
                insertV68Attempt(
                    connection, newJobId, 4, "FINAL_FAILED", "batch-unique-4", false
                ),
                insertV68Attempt(
                    connection, newJobId, 5, "FINAL_FAILED", "batch-unique-5", false
                )
            );
            assertSqlRejectedByAny(connection, batchSql(
                additionalAttempts.get(0), newJobId, batchHandle,
                "bimattempt_" + digest("other-attempt-handle-a"),
                "bimcmd_" + digest("other-command-a"), batchDigest
            ), "uk_bim_lw_batch_handle", "uk_bim_lw_batch_digest");
            String digestB = digest("batch-b");
            assertSqlRejectedBy(connection, batchSql(
                additionalAttempts.get(1), newJobId, "bimbatch_" + digestB,
                attemptHandle,
                "bimcmd_" + digest("other-command-b"), digestB
            ), "uk_bim_lw_attempt_handle");
            assertSqlRejectedByAny(connection, batchSql(
                additionalAttempts.get(2), newJobId,
                "bimbatch_" + batchDigest,
                "bimattempt_" + digest("other-attempt-handle-c"),
                "bimcmd_" + digest("other-command-c"), batchDigest
            ), "uk_bim_lw_batch_handle", "uk_bim_lw_batch_digest");
            String digestD = digest("batch-d");
            assertSqlRejectedBy(connection, batchSql(
                additionalAttempts.get(3), newJobId, "bimbatch_" + digestD,
                "bimattempt_" + digest("other-attempt-handle-d"),
                "bad-command", digestD
            ), "chk_bim_lw_batch_idempotency");

            long mismatchedJobId = insertV70Job(
                connection, fixture, "batch-mismatched-job", 3
            );
            String mismatchDigest = digest("batch-mismatched-job");
            assertSqlRejectedBy(connection, batchSql(
                additionalAttempts.get(0), mismatchedJobId,
                "bimbatch_" + mismatchDigest,
                "bimattempt_" + digest("mismatched-job-attempt"),
                "bimcmd_" + digest("mismatched-job-command"),
                mismatchDigest
            ), "fk_bim_lw_attempt_batch_attempt");

            assertSqlRejectedBy(connection, """
                UPDATE visualization_bim_lw_component_projection_rows
                SET component_name = 'Wall'
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId), "chk_bim_lw_projection_descriptors");
            assertSqlRejectedBy(connection, """
                UPDATE visualization_bim_lw_component_projection_rows
                SET component_name = ' ', component_category = 'IfcWall'
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId), "chk_bim_lw_projection_descriptors");
            assertSqlRejectedBy(connection, """
                UPDATE visualization_bim_lw_component_projection_rows
                SET component_name = 'Wall', component_category = ' '
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId), "chk_bim_lw_projection_descriptors");
            assertSqlRejectedBy(connection, """
                UPDATE visualization_bim_lw_component_projection_rows
                SET component_name = 'Wall', component_category = 'IfcWall',
                    component_type = ' '
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId), "chk_bim_lw_projection_descriptors");
            execute(connection, """
                UPDATE visualization_bim_lw_component_projection_rows
                SET component_name = 'Wall', component_category = 'IfcWall',
                    component_type = 'Exterior', floor_name = 'L01'
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId));
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    component_name, ':', component_category, ':',
                    component_type, ':', floor_name
                )
                FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId))).isEqualTo("Wall:IfcWall:Exterior:L01");
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V69_V70_INVALID_URL", matches = ".+")
    void v68ToV69FailsClosedWhenReadyPointerCannotResolveItsHistoricalGeneration()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V69_V70_INVALID_URL");
        migrate(url, "68");

        long jobId;
        try (Connection connection = connection(url)) {
            CanonicalFixture fixture = insertCanonicalFixture(connection, "invalid-pointer");
            jobId = insertV68Job(
                connection, fixture, "invalid-pointer-job", digest("invalid-pointer-config")
            );
            insertV68Attempt(
                connection, jobId, 1, "FINAL_FAILED", "invalid-pointer-attempt", false
            );
            execute(connection, "SET FOREIGN_KEY_CHECKS = 0");
            try {
                insertVisualPointer(connection, fixture, 999999999L);
            } finally {
                execute(connection, "SET FOREIGN_KEY_CHECKS = 1");
            }
        }

        assertThatThrownBy(() -> migrate(url, "69"))
            .isInstanceOf(RuntimeException.class);

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '69' AND success = 1
                """)).isZero();
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_ready_pointers
                WHERE current_artifact_set_id = 999999999
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_jobs'
                  AND column_name = 'target_generation'
                """)).isZero();
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_ready_pointers'
                  AND column_name = 'current_target_generation'
                """)).isZero();
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_jobs'
                  AND index_name = 'uk_bim_lw_job_target_v68'
                """)).isPositive();
            assertThat(queryString(connection, """
                SELECT status
                FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(jobId))).isEqualTo("PENDING");

            execute(connection, """
                DELETE FROM visualization_bim_lw_ready_pointers
                WHERE current_artifact_set_id = 999999999
                """);
        }

        repair(url);
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    MAX(CAST(version AS UNSIGNED)), ':',
                    SUM(success = 1), ':', SUM(success = 0)
                )
                FROM flyway_schema_history
                WHERE version IS NOT NULL
                """)).isEqualTo("70:" + EXPECTED_VERSIONED_MIGRATIONS + ":0");
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V69_V70_CONCURRENCY_URL", matches = ".+")
    void v70RejectsConcurrentDuplicateGenerationAllocationAtTheDatabaseBoundary()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V69_V70_CONCURRENCY_URL");
        migrate(url, null);
        CanonicalFixture fixture;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "generation-race");
        }

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = executor.submit(() -> insertGenerationCandidate(
                url, fixture, "generation-race-a", ready, start
            ));
            Future<Boolean> second = executor.submit(() -> insertGenerationCandidate(
                url, fixture, "generation-race-b", ready, start
            ));
            ready.await();
            start.countDown();

            assertThat(List.of(first.get(), second.get()))
                .containsExactlyInAnyOrder(true, false);
        }

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_jobs
                WHERE project_id = %d
                  AND model_id = %d
                  AND revision_id = %d
                  AND source_object_version_id = %d
                  AND desired_profile = 'BIM_VIEW'
                  AND target_generation = 1
                """.formatted(
                    fixture.projectId(),
                    fixture.modelId(),
                    fixture.revisionId(),
                    fixture.sourceObjectVersionId()
                ))).isEqualTo(1);
        }
    }

    private static boolean insertGenerationCandidate(
        String url,
        CanonicalFixture fixture,
        String seed,
        CountDownLatch ready,
        CountDownLatch start
    ) throws Exception {
        ready.countDown();
        start.await();
        try (Connection connection = connection(url)) {
            insertV70Job(connection, fixture, seed, 1);
            return true;
        } catch (SQLException expectedDuplicateGeneration) {
            assertThat(expectedDuplicateGeneration.getMessage())
                .contains("uk_bim_lw_job_scope_generation");
            return false;
        }
    }

    private static CanonicalFixture insertCanonicalFixture(Connection connection, String seed)
        throws SQLException {
        String sourceChecksum = digest(seed + "-source");
        long sourceSize = 4096;
        long fileId = insertFile(connection, seed, sourceChecksum, sourceSize);
        long modelId = insertModel(connection, fileId, seed);
        long sourceStorageObjectId = insertStorageObject(
            connection, seed + "-source", sourceChecksum, sourceSize
        );
        long sourceObjectVersionId = insertObjectVersion(
            connection, fileId, sourceStorageObjectId, sourceChecksum, sourceSize
        );
        long revisionId = insertRevision(
            connection, fileId, seed, sourceChecksum, sourceSize
        );
        long revisionObjectId = insertRevisionObject(
            connection, fileId, revisionId, sourceObjectVersionId
        );
        execute(connection, """
            UPDATE data_file_resources SET current_revision_id = %d WHERE id = %d
            """.formatted(revisionId, fileId));
        return new CanonicalFixture(
            1L,
            fileId,
            modelId,
            revisionId,
            sourceObjectVersionId,
            revisionObjectId,
            sourceChecksum,
            sourceSize
        );
    }

    private static long insertV68Job(
        Connection connection,
        CanonicalFixture fixture,
        String seed,
        String configHash
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_jobs (
                job_key, project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version, desired_config_hash,
                source_checksum, source_size_bytes, source_mime_type
            ) VALUES (
                '%s', %d, %d, %d, %d, %d, %d,
                'BIM_VIEW', 'bim-lw-artifact-set/2', '%s', '%s', '%s',
                '%s', %d, 'application/x-step'
            )
            """.formatted(
                digest(seed),
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                fixture.revisionId(),
                fixture.revisionObjectId(),
                fixture.sourceObjectVersionId(),
                WORKER_BUILD,
                CONVERTER_VERSION,
                configHash,
                fixture.sourceChecksum(),
                fixture.sourceSize()
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertV70Job(
        Connection connection,
        CanonicalFixture fixture,
        String seed,
        long generation
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_jobs (
                job_key, project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version, desired_config_hash,
                target_generation, source_checksum, source_size_bytes, source_mime_type
            ) VALUES (
                '%s', %d, %d, %d, %d, %d, %d,
                'BIM_VIEW', 'bim-lw-artifact-set/2', '%s', '%s', '%s',
                %d, '%s', %d, 'application/x-step'
            )
            """.formatted(
                digest(seed),
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                fixture.revisionId(),
                fixture.revisionObjectId(),
                fixture.sourceObjectVersionId(),
                WORKER_BUILD,
                CONVERTER_VERSION,
                digest(seed + "-config"),
                generation,
                fixture.sourceChecksum(),
                fixture.sourceSize()
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertV68Attempt(
        Connection connection,
        long jobId,
        int attemptNo,
        String status,
        String seed,
        boolean active
    ) throws SQLException {
        String leaseOwner = active ? "'migration-worker'" : "NULL";
        String leaseExpiresAt = active ? "DATE_ADD(NOW(), INTERVAL 5 MINUTE)" : "NULL";
        String startedAt = active ? "NOW()" : "NULL";
        String finishedAt = active ? "NULL" : "NOW()";
        execute(connection, """
            INSERT INTO visualization_bim_lw_attempts (
                job_id, attempt_no, provider_id, worker_build_id,
                converter_version, provider_version, config_digest,
                status, lease_epoch, fencing_token,
                lease_owner, lease_expires_at, started_at, finished_at
            ) VALUES (
                %d, %d, 'OPEN_IFC', '%s', '%s', 'provider-test', '%s',
                '%s', 1, '%s', %s, %s, %s, %s
            )
            """.formatted(
                jobId,
                attemptNo,
                WORKER_BUILD,
                CONVERTER_VERSION,
                digest(seed + "-config"),
                status,
                digest(seed + "-fence"),
                leaseOwner,
                leaseExpiresAt,
                startedAt,
                finishedAt
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertArtifactSet(
        Connection connection,
        CanonicalFixture fixture,
        long jobId,
        long attemptId,
        String seed
    ) throws SQLException {
        String manifestChecksum = digest(seed + "-manifest");
        long manifestObjectId = insertStorageObject(
            connection, seed + "-manifest", manifestChecksum, 512
        );
        execute(connection, """
            INSERT INTO visualization_bim_lw_artifact_sets (
                job_id, attempt_id, project_id, model_id, file_id, revision_id,
                source_object_version_id, desired_profile, artifact_set_digest,
                manifest_storage_object_id, manifest_checksum, manifest_size_bytes
            ) VALUES (
                %d, %d, %d, %d, %d, %d,
                %d, 'BIM_VIEW', '%s', %d, '%s', 512
            )
            """.formatted(
                jobId,
                attemptId,
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                fixture.revisionId(),
                fixture.sourceObjectVersionId(),
                digest(seed + "-set"),
                manifestObjectId,
                manifestChecksum
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static void insertProjectionRow(
        Connection connection,
        CanonicalFixture fixture,
        long artifactSetId,
        String localId
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_component_projection_rows (
                artifact_set_id, project_id, model_id, file_id,
                component_local_id, source_system, source_stable_id, mapping_status
            ) VALUES (
                %d, %d, %d, %d, '%s', 'IFC', '%s', 'UNMAPPED'
            )
            """.formatted(
                artifactSetId,
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                localId,
                localId + "-source"
            ));
    }

    private static void insertVisualPointer(
        Connection connection,
        CanonicalFixture fixture,
        long artifactSetId
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_ready_pointers (
                project_id, model_id, file_id, revision_id,
                source_object_version_id, desired_profile, readiness_level,
                current_artifact_set_id
            ) VALUES (
                %d, %d, %d, %d, %d, 'BIM_VIEW', 'VISUAL', %d
            )
            """.formatted(
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                fixture.revisionId(),
                fixture.sourceObjectVersionId(),
                artifactSetId
            ));
    }

    private static void insertBatch(
        Connection connection,
        long attemptId,
        long jobId,
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String batchDigest
    ) throws SQLException {
        execute(connection, batchSql(
            attemptId,
            jobId,
            batchHandle,
            attemptHandle,
            idempotencyKey,
            batchDigest
        ));
    }

    private static String batchSql(
        long attemptId,
        long jobId,
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String batchDigest
    ) {
        return """
            INSERT INTO visualization_bim_lw_attempt_artifact_batches (
                attempt_id, job_id, batch_handle, attempt_handle,
                idempotency_key, batch_digest
            ) VALUES (%d, %d, '%s', '%s', '%s', '%s')
            """.formatted(
                attemptId,
                jobId,
                batchHandle,
                attemptHandle,
                idempotencyKey,
                batchDigest
            );
    }

    private static long insertFile(
        Connection connection,
        String seed,
        String checksum,
        long size
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type,
                size_bytes, storage_uri, checksum, process_status
            ) VALUES (
                1, '%s.ifc', 'MODEL', 'application/x-step',
                %d, 'bim-lw-v69-v70://%s', '%s', 'READY'
            )
            """.formatted(seed, size, UUID.randomUUID(), checksum));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertModel(Connection connection, long fileId, String seed)
        throws SQLException {
        execute(connection, """
            INSERT INTO data_model_integrations (
                project_id, name, model_file_id, status
            ) VALUES (1, '%s-model-%s', %d, 'DRAFT')
            """.formatted(seed, UUID.randomUUID(), fileId));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertStorageObject(
        Connection connection,
        String seed,
        String checksum,
        long size
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, checksum, size_bytes,
                storage_state, migration_status, last_verified_at
            ) VALUES (
                'MINIO', 'isolated-test', '%s/%s', '%s', %d,
                'OBJECT_STORED', 'NOT_REQUIRED', NOW()
            )
            """.formatted(seed, UUID.randomUUID(), checksum, size));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertObjectVersion(
        Connection connection,
        long fileId,
        long storageObjectId,
        String checksum,
        long size
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum,
                content_type, size_bytes, last_verified_at
            ) VALUES (
                %d, %d, '1', 1,
                'OBJECT_STORED', 'COMPLETED', '%s',
                'application/x-step', %d, NOW()
            )
            """.formatted(fileId, storageObjectId, checksum, size));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertRevision(
        Connection connection,
        long fileId,
        String seed,
        String checksum,
        long size
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_revisions (
                project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type,
                size_bytes, checksum, status, processed_at
            ) VALUES (
                1, %d, 1, 'V1', '%s', '%s.ifc', 'application/x-step',
                %d, '%s', 'READY', NOW()
            )
            """.formatted(fileId, UUID.randomUUID(), seed, size, checksum));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertRevisionObject(
        Connection connection,
        long fileId,
        long revisionId,
        long sourceObjectVersionId
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_revision_objects (
                project_id, file_id, revision_id, object_version_id,
                binding_type, current_read
            ) VALUES (1, %d, %d, %d, 'UPLOAD_SOURCE', 1)
            """.formatted(fileId, revisionId, sourceObjectVersionId));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static void migrate(String url, String target) {
        var configuration = flywayConfiguration(url)
            .cleanDisabled(true);
        configuration.target(target == null ? TARGET_VERSION : target);
        configuration.load().migrate();
    }

    private static void repair(String url) {
        flywayConfiguration(url)
            .cleanDisabled(true)
            .load()
            .repair();
    }

    private static org.flywaydb.core.api.configuration.FluentConfiguration
        flywayConfiguration(String url) {
        return Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("BIM_LW_V69_V70_TEST_USERNAME"),
                requiredEnvironment("BIM_LW_V69_V70_TEST_PASSWORD")
            )
            .locations("classpath:db/migration");
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(
            url,
            requiredEnvironment("BIM_LW_V69_V70_TEST_USERNAME"),
            requiredEnvironment("BIM_LW_V69_V70_TEST_PASSWORD")
        );
    }

    private static void assertSqlRejectedBy(
        Connection connection,
        String sql,
        String expectedConstraint
    ) {
        assertThatThrownBy(() -> execute(connection, sql))
            .isInstanceOf(SQLException.class)
            .hasMessageContaining(expectedConstraint);
    }

    private static void assertSqlRejectedByAny(
        Connection connection,
        String sql,
        String... expectedConstraints
    ) {
        assertThatThrownBy(() -> execute(connection, sql))
            .isInstanceOf(SQLException.class)
            .satisfies(error -> assertThat(error.getMessage())
                .containsAnyOf(expectedConstraints));
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int queryInt(Connection connection, String sql) throws SQLException {
        return (int) queryLong(connection, sql);
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(sql)
        ) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getLong(1);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(sql)
        ) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(1);
        }
    }

    private static String digest(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                digest.digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record CanonicalFixture(
        long projectId,
        long fileId,
        long modelId,
        long revisionId,
        long sourceObjectVersionId,
        long revisionObjectId,
        String sourceChecksum,
        long sourceSize
    ) {
    }
}
