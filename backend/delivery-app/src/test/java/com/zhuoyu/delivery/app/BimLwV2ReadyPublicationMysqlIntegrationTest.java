package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2OperationIdentityFactory;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.CreateJobCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.PublishReadyCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartAttemptCommand;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Real MySQL 8.4 evidence for the final BIM-LW V2 VISUAL READY transaction.
 */
class BimLwV2ReadyPublicationMysqlIntegrationTest {

    private static final List<String> SLOT_CODES = List.of(
        "FRAGMENTS_MODEL",
        "PROPERTIES",
        "RELATIONS",
        "COMPONENT_INDEX",
        "MODEL_METADATA",
        "QUALITY_REPORT",
        "THUMBNAIL_IMAGE",
        "PREVIEW_IMAGE"
    );
    private static final String PACKAGE_SCHEMA_VERSION = "bim-lw-artifact-set/3";
    private static final String WORKER_BUILD_ID = "ready-mysql-worker";
    private static final String CONVERTER_VERSION = "ready-mysql-converter";
    private static final String CONFIG_DIGEST = digest("ready-mysql-config");

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V2_READY_CONCURRENCY_URL",
        matches = ".+"
    )
    void concurrentFirstReadyPublishesOnceAndTheContenderReplaysExactly()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_READY_CONCURRENCY_URL");
        migrate(url);
        ReadyScenario scenario = createReadyScenario(url, "ready-race");
        PublicationRace race = publicationRace(url);

        try (
            var firstExecutor = Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "bim-lw-ready-first")
            );
            var secondExecutor = Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "bim-lw-ready-second")
            )
        ) {
            var first = firstExecutor.submit(() -> race.firstRepository()
                .publishVisualReady(scenario.command()));
            assertThat(race.awaitFirstCanonicalLock(10, TimeUnit.SECONDS)).isTrue();

            var second = secondExecutor.submit(() -> race.secondRepository()
                .publishVisualReady(scenario.command()));
            assertThat(race.awaitSecondCanonicalQuery(10, TimeUnit.SECONDS)).isTrue();
            assertThat(second.isDone()).isFalse();
            race.releaseFirstCanonicalLock();

            List<BimLwV2PublicationRepository.PublicationResult> results = List.of(
                first.get(20, TimeUnit.SECONDS),
                second.get(20, TimeUnit.SECONDS)
            );
            assertThat(results.get(1)).isEqualTo(results.get(0));
        } finally {
            race.releaseFirstCanonicalLock();
        }

        assertExactlyOneReadyPublication(url, scenario);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V2_READY_ROLLBACK_URL",
        matches = ".+"
    )
    void outboxFailureRollsBackEveryReadyMutationAndTheSameCommandRetries()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_READY_ROLLBACK_URL");
        migrate(url);
        ReadyScenario scenario = createReadyScenario(url, "ready-rollback");
        String trigger = "bim_lw_test_reject_ready_outbox";

        try (Connection connection = connection(url)) {
            dropTrigger(connection, trigger);
            execute(connection, """
                CREATE TRIGGER %s
                BEFORE INSERT ON visualization_bim_lw_outbox
                FOR EACH ROW
                SIGNAL SQLSTATE '45000'
                  SET MESSAGE_TEXT = 'forced READY outbox failure'
                """.formatted(trigger));
        }

        try {
            assertThatThrownBy(() -> repository(url).publishVisualReady(
                scenario.command()
            ))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("forced READY outbox failure");
            assertReadyPublicationRolledBack(url, scenario);
        } finally {
            try (Connection connection = connection(url)) {
                dropTrigger(connection, trigger);
            }
        }

        var retry = repository(url).publishVisualReady(scenario.command());
        assertThat(retry.currentArtifactSetId()).isEqualTo(scenario.artifactSetId());
        assertExactlyOneReadyPublication(url, scenario);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V2_RECOVERY_SUCCESS_URL",
        matches = ".+"
    )
    void expiredPublishingRecoveryReusesTheExactAttemptAndPublishesOnce()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_RECOVERY_SUCCESS_URL");
        migrate(url);
        ReadyScenario scenario = createReadyScenario(url, "ready-recovery");
        expireAttemptLease(url, scenario.attemptId());

        var recoveryRepository = recoveryRepository(url);
        String recoveryFence = digest("ready-recovery-fence");
        var recovery = recoveryRepository.claimOutcomeUnknown(
            new BimLwV2PublicationRecoveryRepository.ClaimRecoveryCommand(
                scenario.jobId(),
                scenario.attemptId(),
                "ready-recovery-worker",
                recoveryFence,
                300L
            )
        );

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(status, ':', lease_epoch, ':', lease_owner)
                FROM visualization_bim_lw_attempts WHERE id = %d
                """.formatted(scenario.attemptId())))
                .isEqualTo("OUTCOME_UNKNOWN:2:ready-recovery-worker");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(scenario.jobId())))
                .isEqualTo("OUTCOME_UNKNOWN");
        }

        var claim = recoveryRepository.promoteCompletedBatch(
            new BimLwV2PublicationRecoveryRepository.PromoteCompletedCommand(
                recovery
            )
        );
        var batch = recovery.batchCommand();
        UUID readyEvent = new BimLwV2OperationIdentityFactory()
            .deriveReadyEventId(
                batch.batchHandle(),
                batch.attemptHandle(),
                batch.idempotencyKey()
            );
        PublishReadyCommand recoveredCommand = new PublishReadyCommand(
            recovery.artifactSetId(),
            claim.attemptId(),
            claim.leaseEpoch(),
            claim.fencingToken(),
            readyEvent.toString(),
            batch.idempotencyKey().value()
        );
        repository(url).publishVisualReady(recoveredCommand);

        assertExactlyOneReadyPublication(
            url,
            new ReadyScenario(
                scenario.jobId(),
                scenario.attemptId(),
                scenario.artifactSetId(),
                recoveredCommand
            )
        );
        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(scenario.jobId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_attempts
                WHERE job_id = %d
                """.formatted(scenario.jobId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets
                WHERE job_id = %d
                """.formatted(scenario.jobId()))).isEqualTo(1);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V2_RECOVERY_CONCURRENCY_URL",
        matches = ".+"
    )
    void concurrentRecoverersHaveOneWinnerAndAnExpiredWinnerCannotPromote()
        throws Exception {
        String url = requiredEnvironment(
            "BIM_LW_V2_RECOVERY_CONCURRENCY_URL"
        );
        migrate(url);
        ReadyScenario raceScenario = createReadyScenario(url, "recovery-race");
        expireAttemptLease(url, raceScenario.attemptId());

        CountDownLatch start = new CountDownLatch(1);
        try (
            var executor = Executors.newFixedThreadPool(
                2,
                runnable -> new Thread(runnable, "bim-lw-recovery-race")
            )
        ) {
            Future<Boolean> first = executor.submit(() -> claimAfterStart(
                start,
                recoveryRepository(url),
                raceScenario,
                "recovery-race-a",
                digest("recovery-race-fence-a")
            ));
            Future<Boolean> second = executor.submit(() -> claimAfterStart(
                start,
                recoveryRepository(url),
                raceScenario,
                "recovery-race-b",
                digest("recovery-race-fence-b")
            ));
            start.countDown();
            assertThat(List.of(
                first.get(20, TimeUnit.SECONDS),
                second.get(20, TimeUnit.SECONDS)
            )).containsExactlyInAnyOrder(true, false);
        }
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(status, ':', lease_epoch)
                FROM visualization_bim_lw_attempts WHERE id = %d
                """.formatted(raceScenario.attemptId())))
                .isEqualTo("OUTCOME_UNKNOWN:2");
        }

        ReadyScenario expiredScenario = createReadyScenario(
            url,
            "recovery-expired"
        );
        expireAttemptLease(url, expiredScenario.attemptId());
        var repository = recoveryRepository(url);
        var recovery = repository.claimOutcomeUnknown(
            new BimLwV2PublicationRecoveryRepository.ClaimRecoveryCommand(
                expiredScenario.jobId(),
                expiredScenario.attemptId(),
                "recovery-expired-worker",
                digest("recovery-expired-fence"),
                300L
            )
        );
        expireAttemptLease(url, expiredScenario.attemptId());

        assertThatThrownBy(() -> repository.promoteCompletedBatch(
            new BimLwV2PublicationRecoveryRepository.PromoteCompletedCommand(
                recovery
            )
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease");
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_attempts WHERE id = %d
                """.formatted(expiredScenario.attemptId())))
                .isEqualTo("OUTCOME_UNKNOWN");
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers
                WHERE current_artifact_set_id = %d
                """.formatted(expiredScenario.artifactSetId()))).isZero();
        }
    }

    private static ReadyScenario createReadyScenario(String url, String seed)
        throws Exception {
        CanonicalFixture canonical;
        try (Connection connection = connection(url)) {
            canonical = insertCanonicalFixture(connection, seed);
        }

        BimLwV2PublicationRepository repository = repository(url);
        long jobId = repository.createOrFindJob(new CreateJobCommand(
            digest(seed + "-job"),
            canonical.projectId(),
            canonical.modelId(),
            canonical.fileId(),
            canonical.revisionId(),
            canonical.revisionObjectId(),
            canonical.sourceObjectVersionId(),
            "BIM_VIEW",
            PACKAGE_SCHEMA_VERSION,
            WORKER_BUILD_ID,
            CONVERTER_VERSION,
            CONFIG_DIGEST,
            canonical.sourceChecksum(),
            canonical.sourceSize(),
            "application/x-step"
        ));
        String fencingToken = digest(seed + "-fence");
        var started = repository.startAttempt(new StartAttemptCommand(
            jobId,
            "OPEN_IFC",
            WORKER_BUILD_ID,
            CONVERTER_VERSION,
            "ready-mysql-provider",
            CONFIG_DIGEST,
            fencingToken,
            "ready-mysql-worker",
            300
        ));

        long artifactSetId;
        try (Connection connection = connection(url)) {
            artifactSetId = insertReadyArtifactSet(
                connection,
                canonical,
                jobId,
                started.attemptId(),
                seed
            );
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING'
                WHERE id = %d
                """.formatted(started.attemptId()));
        }

        return new ReadyScenario(
            jobId,
            started.attemptId(),
            artifactSetId,
            new PublishReadyCommand(
                artifactSetId,
                started.attemptId(),
                started.leaseEpoch(),
                fencingToken,
                UUID.randomUUID().toString(),
                "ready:" + artifactSetId
            )
        );
    }

    private static long insertReadyArtifactSet(
        Connection connection,
        CanonicalFixture canonical,
        long jobId,
        long attemptId,
        String seed
    ) throws SQLException {
        String manifestChecksum = digest(seed + "-manifest");
        long manifestObjectId = insertStorageObject(
            connection,
            seed + "-manifest",
            manifestChecksum,
            512
        );
        markStorageObjectCompleted(connection, manifestObjectId);
        String artifactSetDigest = digest(seed + "-set");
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
                canonical.projectId(),
                canonical.modelId(),
                canonical.fileId(),
                canonical.revisionId(),
                canonical.sourceObjectVersionId(),
                artifactSetDigest,
                manifestObjectId,
                manifestChecksum
            ));
        long artifactSetId = queryLong(connection, "SELECT LAST_INSERT_ID()");

        for (int index = 0; index < SLOT_CODES.size(); index++) {
            String slotCode = SLOT_CODES.get(index);
            String checksum = digest(seed + "-" + slotCode);
            long size = 100L + index;
            long objectId = insertStorageObject(
                connection,
                seed + "-" + slotCode,
                checksum,
                size
            );
            markStorageObjectCompleted(connection, objectId);
            execute(connection, """
                INSERT INTO visualization_bim_lw_artifact_slots (
                    artifact_set_id, slot_code, storage_object_id,
                    checksum, size_bytes, content_type,
                    verification_status, verified_at
                ) VALUES (
                    %d, '%s', %d, '%s', %d,
                    'application/octet-stream', 'VERIFIED', NOW()
                )
                """.formatted(
                    artifactSetId,
                    slotCode,
                    objectId,
                    checksum,
                    size
                ));
        }

        for (int index = 1; index <= 2; index++) {
            execute(connection, """
                INSERT INTO visualization_bim_lw_component_projection_rows (
                    artifact_set_id, project_id, model_id, file_id,
                    component_local_id, source_system,
                    source_stable_id, mapping_status
                ) VALUES (
                    %d, %d, %d, %d,
                    'local-%d', 'IFC_GLOBAL_ID', 'source-%d', 'UNMAPPED'
                )
                """.formatted(
                    artifactSetId,
                    canonical.projectId(),
                    canonical.modelId(),
                    canonical.fileId(),
                    index,
                    index
                ));
        }
        execute(connection, """
            INSERT INTO visualization_bim_lw_component_projection_headers (
                artifact_set_id, projection_version, artifact_set_digest, row_count,
                component_index_digest, properties_digest, relations_digest,
                status, completed_at
            ) VALUES (
                %d, 'bim-component-projection/1', '%s', 2,
                '%s', '%s', '%s', 'COMPLETE', NOW()
            )
            """.formatted(
                artifactSetId,
                artifactSetDigest,
                digest(seed + "-COMPONENT_INDEX"),
                digest(seed + "-PROPERTIES"),
                digest(seed + "-RELATIONS")
            ));
        prepareExactV70StorageEvidence(
            connection,
            jobId,
            attemptId,
            artifactSetId,
            seed
        );
        return artifactSetId;
    }

    private static void prepareExactV70StorageEvidence(
        Connection connection,
        long jobId,
        long attemptId,
        long artifactSetId,
        String seed
    ) throws SQLException {
        String batchDigest = digest("ready-batch:" + attemptId);
        String batchHandle = "bimbatch_" + batchDigest;
        String attemptHandle = "bimattempt_" + digest("ready-attempt:" + attemptId);
        String idempotencyKey = "bimcmd_" + digest("ready-command:" + attemptId);
        execute(connection, """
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
            ));

        String sourceUriDigest = digest(
            "BIM_LW_ARTIFACT_V2_BATCH\u0000"
                + batchHandle
                + "\u0000"
                + attemptHandle
        );
        long manifestObjectId = queryLong(connection, """
            SELECT manifest_storage_object_id
            FROM visualization_bim_lw_artifact_sets
            WHERE id = %d
            """.formatted(artifactSetId));
        prepareStorageEvidence(
            connection,
            manifestObjectId,
            sourceUriDigest,
            digest(
                "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                    + batchHandle
                    + "\u0000"
                    + attemptHandle
                    + "\u0000MANIFEST\u0000"
                    + idempotencyKey
            ),
            "application/json",
            seed + "-manifest"
        );
        execute(connection, """
            UPDATE visualization_bim_lw_artifact_sets
            SET status = 'VALIDATING', manifest_content_type = 'application/json'
            WHERE id = %d
            """.formatted(artifactSetId));

        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery("""
                SELECT slot_code, storage_object_id, content_type
                FROM visualization_bim_lw_artifact_slots
                WHERE artifact_set_id = %d
                ORDER BY slot_code
                """.formatted(artifactSetId))
        ) {
            while (resultSet.next()) {
                String slotCode = resultSet.getString("slot_code");
                prepareStorageEvidence(
                    connection,
                    resultSet.getLong("storage_object_id"),
                    sourceUriDigest,
                    digest(
                        "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                            + batchHandle
                            + "\u0000"
                            + attemptHandle
                            + "\u0000"
                            + slotCode
                            + "\u0000"
                            + idempotencyKey
                    ),
                    resultSet.getString("content_type"),
                    seed + "-" + slotCode
                );
            }
        }
    }

    private static void prepareStorageEvidence(
        Connection connection,
        long storageObjectId,
        String sourceUriDigest,
        String sourcePathDigest,
        String contentType,
        String versionSeed
    ) throws SQLException {
        execute(connection, """
            UPDATE data_storage_objects
            SET object_version = '%s',
                source_provider = 'BIM_LW_ARTIFACT',
                source_uri_digest = '%s',
                source_path_digest = '%s',
                content_type = '%s',
                storage_state = 'OBJECT_STORED',
                migration_status = 'COMPLETED',
                deleted = 0,
                last_verified_at = NOW()
            WHERE id = %d
            """.formatted(
                digest(versionSeed),
                sourceUriDigest,
                sourcePathDigest,
                contentType,
                storageObjectId
            ));
    }

    private static CanonicalFixture insertCanonicalFixture(
        Connection connection,
        String seed
    ) throws SQLException {
        String sourceChecksum = digest(seed + "-source");
        long sourceSize = 4096;
        long fileId = insertFile(connection, seed, sourceChecksum, sourceSize);
        long modelId = insertModel(connection, fileId, seed);
        long sourceStorageObjectId = insertStorageObject(
            connection,
            seed + "-source",
            sourceChecksum,
            sourceSize
        );
        markStorageObjectCompleted(connection, sourceStorageObjectId);
        long sourceObjectVersionId = insertObjectVersion(
            connection,
            fileId,
            sourceStorageObjectId,
            sourceChecksum,
            sourceSize
        );
        long revisionId = insertRevision(
            connection,
            fileId,
            seed,
            sourceChecksum,
            sourceSize
        );
        long revisionObjectId = insertRevisionObject(
            connection,
            fileId,
            revisionId,
            sourceObjectVersionId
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
                %d, 'bim-lw-ready-test://%s', '%s', 'READY'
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
                'MINIO', 'isolated-ready-test', '%s/%s', '%s', %d,
                'OBJECT_STORED', 'NOT_REQUIRED', NOW()
            )
            """.formatted(seed, UUID.randomUUID(), checksum, size));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static void markStorageObjectCompleted(
        Connection connection,
        long storageObjectId
    ) throws SQLException {
        execute(connection, """
            UPDATE data_storage_objects
            SET migration_status = 'COMPLETED'
            WHERE id = %d
            """.formatted(storageObjectId));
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

    private static void assertExactlyOneReadyPublication(
        String url,
        ReadyScenario scenario
    ) throws SQLException {
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(scenario.jobId()))).isEqualTo("READY");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_attempts WHERE id = %d
                """.formatted(scenario.attemptId()))).isEqualTo("SUCCEEDED");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_artifact_sets WHERE id = %d
                """.formatted(scenario.artifactSetId()))).isEqualTo("READY");
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets
                WHERE attempt_id = %d
                """.formatted(scenario.attemptId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_artifact_slots
                WHERE artifact_set_id = %d
                """.formatted(scenario.artifactSetId()))).isEqualTo(8);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_component_projection_headers
                WHERE artifact_set_id = %d
                """.formatted(scenario.artifactSetId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = %d
                """.formatted(scenario.artifactSetId()))).isEqualTo(2);
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    COUNT(*), ':', MIN(current_artifact_set_id), ':',
                    MIN(pointer_epoch), ':',
                    SUM(previous_artifact_set_id IS NOT NULL)
                )
                FROM visualization_bim_lw_ready_pointers
                WHERE current_artifact_set_id = %d
                """.formatted(scenario.artifactSetId())))
                .isEqualTo("1:" + scenario.artifactSetId() + ":1:0");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_outbox
                WHERE event_id = '%s'
                  AND idempotency_key = '%s'
                  AND artifact_set_id = %d
                """.formatted(
                    scenario.command().eventId(),
                    scenario.command().idempotencyKey(),
                    scenario.artifactSetId()
                ))).isEqualTo(1);
        }
    }

    private static void assertReadyPublicationRolledBack(
        String url,
        ReadyScenario scenario
    ) throws SQLException {
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(scenario.jobId()))).isEqualTo("RUNNING");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_attempts WHERE id = %d
                """.formatted(scenario.attemptId()))).isEqualTo("PUBLISHING");
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_attempts
                WHERE id = %d
                  AND finished_at IS NULL
                  AND lease_owner = 'ready-mysql-worker'
                """.formatted(scenario.attemptId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets
                WHERE id = %d
                  AND status = 'VALIDATING'
                  AND ready_at IS NULL
                """.formatted(scenario.artifactSetId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers
                WHERE current_artifact_set_id = %d
                """.formatted(scenario.artifactSetId()))).isZero();
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_outbox
                WHERE artifact_set_id = %d
                """.formatted(scenario.artifactSetId()))).isZero();
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets
                WHERE attempt_id = %d
                """.formatted(scenario.attemptId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_component_projection_headers
                WHERE artifact_set_id = %d
                """.formatted(scenario.artifactSetId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = %d
                """.formatted(scenario.artifactSetId()))).isEqualTo(2);
        }
    }

    private static PublicationRace publicationRace(String url) {
        DriverManagerDataSource firstDataSource = dataSource(url);
        DriverManagerDataSource secondDataSource = dataSource(url);
        PublicationRaceCoordinator coordinator = new PublicationRaceCoordinator();
        var firstTemplate = new CoordinatedPublicationJdbcTemplate(
            firstDataSource,
            coordinator,
            RaceRole.FIRST
        );
        var secondTemplate = new CoordinatedPublicationJdbcTemplate(
            secondDataSource,
            coordinator,
            RaceRole.SECOND
        );
        return new PublicationRace(
            new BimLwV2PublicationRepository(
                firstTemplate,
                new DataSourceTransactionManager(firstDataSource)
            ),
            new BimLwV2PublicationRepository(
                secondTemplate,
                new DataSourceTransactionManager(secondDataSource)
            ),
            coordinator
        );
    }

    private static boolean claimAfterStart(
        CountDownLatch start,
        BimLwV2PublicationRecoveryRepository repository,
        ReadyScenario scenario,
        String owner,
        String fence
    ) throws InterruptedException {
        if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException(
                "Timed out waiting to start the recovery race"
            );
        }
        try {
            repository.claimOutcomeUnknown(
                new BimLwV2PublicationRecoveryRepository.ClaimRecoveryCommand(
                    scenario.jobId(),
                    scenario.attemptId(),
                    owner,
                    fence,
                    300L
                )
            );
            return true;
        } catch (IllegalStateException lostRace) {
            assertThat(lostRace.getMessage()).contains("lease");
            return false;
        }
    }

    private static void expireAttemptLease(String url, long attemptId)
        throws SQLException {
        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET lease_expires_at = DATE_SUB(NOW(), INTERVAL 1 SECOND)
                WHERE id = %d
                """.formatted(attemptId));
        }
    }

    private static BimLwV2PublicationRepository repository(String url) {
        DriverManagerDataSource dataSource = dataSource(url);
        return new BimLwV2PublicationRepository(
            new NamedParameterJdbcTemplate(dataSource),
            new DataSourceTransactionManager(dataSource)
        );
    }

    private static BimLwV2PublicationRecoveryRepository recoveryRepository(
        String url
    ) {
        DriverManagerDataSource dataSource = dataSource(url);
        return new BimLwV2PublicationRecoveryRepository(
            new NamedParameterJdbcTemplate(dataSource),
            new DataSourceTransactionManager(dataSource)
        );
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(
            url,
            requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
            requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
        );
    }

    private static void migrate(String url) {
        Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
                requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
            )
            .locations("classpath:db/migration")
            .target("70")
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(
            url,
            requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
            requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
        );
    }

    private static void dropTrigger(Connection connection, String name)
        throws SQLException {
        execute(connection, "DROP TRIGGER IF EXISTS " + name);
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

    private static String queryString(Connection connection, String sql)
        throws SQLException {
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

    private enum RaceRole {
        FIRST,
        SECOND
    }

    private static final class CoordinatedPublicationJdbcTemplate
        extends NamedParameterJdbcTemplate {

        private final PublicationRaceCoordinator coordinator;
        private final RaceRole role;

        private CoordinatedPublicationJdbcTemplate(
            DriverManagerDataSource dataSource,
            PublicationRaceCoordinator coordinator,
            RaceRole role
        ) {
            super(dataSource);
            this.coordinator = coordinator;
            this.role = role;
        }

        @Override
        public <T> List<T> queryForList(
            String sql,
            Map<String, ?> parameterMap,
            Class<T> elementType
        ) {
            boolean canonicalLock = sql.contains("FROM data_file_revision_objects")
                && sql.contains("FOR UPDATE");
            if (canonicalLock && role == RaceRole.SECOND) {
                coordinator.secondCanonicalQuery.countDown();
            }
            List<T> rows = super.queryForList(sql, parameterMap, elementType);
            if (canonicalLock && role == RaceRole.FIRST) {
                coordinator.firstCanonicalLocked.countDown();
                try {
                    if (!coordinator.releaseFirstCanonical.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                            "Timed out while holding the first READY publication lock"
                        );
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                        "Interrupted while holding the first READY publication lock",
                        exception
                    );
                }
            }
            return rows;
        }
    }

    private static final class PublicationRaceCoordinator {

        private final CountDownLatch firstCanonicalLocked = new CountDownLatch(1);
        private final CountDownLatch releaseFirstCanonical = new CountDownLatch(1);
        private final CountDownLatch secondCanonicalQuery = new CountDownLatch(1);
    }

    private record PublicationRace(
        BimLwV2PublicationRepository firstRepository,
        BimLwV2PublicationRepository secondRepository,
        PublicationRaceCoordinator coordinator
    ) {

        private boolean awaitFirstCanonicalLock(long timeout, TimeUnit unit)
            throws InterruptedException {
            return coordinator.firstCanonicalLocked.await(timeout, unit);
        }

        private boolean awaitSecondCanonicalQuery(long timeout, TimeUnit unit)
            throws InterruptedException {
            return coordinator.secondCanonicalQuery.await(timeout, unit);
        }

        private void releaseFirstCanonicalLock() {
            coordinator.releaseFirstCanonical.countDown();
        }
    }

    private record ReadyScenario(
        long jobId,
        long attemptId,
        long artifactSetId,
        PublishReadyCommand command
    ) {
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
