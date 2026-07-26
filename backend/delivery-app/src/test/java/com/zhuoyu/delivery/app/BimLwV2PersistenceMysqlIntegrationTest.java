package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BimLwV2PersistenceMysqlIntegrationTest {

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
    private static final String PACKAGE_SCHEMA_VERSION = "bim-lw-artifact-set/2";
    private static final String DESIRED_WORKER_BUILD_ID = "worker-build-test";
    private static final String DESIRED_CONVERTER_VERSION = "converter-0.1-test";
    private static final String DESIRED_CONFIG_HASH = digest("desired-config");

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_FRESH_URL", matches = ".+")
    void freshV1ToV68EnforcesScopedPublicationAndProviderNeutralDesiredTarget()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '68' AND success = 1
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                    'visualization_bim_lw_jobs',
                    'visualization_bim_lw_attempts',
                    'visualization_bim_lw_artifact_sets',
                    'visualization_bim_lw_artifact_slots',
                    'visualization_bim_lw_ready_pointers',
                    'visualization_bim_lw_outbox',
                    'visualization_bim_lw_component_projection_headers',
                    'visualization_bim_lw_component_projection_rows',
                    'visualization_bim_lw_component_identities'
                  )
                """)).isEqualTo(9);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name LIKE 'visualization_bim_lw_%'
                  AND column_name IN ('bucket', 'object_key', 'storage_uri', 'nas_path')
                """)).isZero();
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_jobs'
                  AND column_name = 'provider_id'
                """)).isZero();
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_attempts'
                  AND column_name = 'provider_id'
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_jobs'
                  AND column_name IN (
                    'desired_worker_build_id',
                    'desired_converter_version',
                    'desired_config_hash'
                  )
                """)).isEqualTo(3);
        }

        CanonicalFixture canonical;
        try (Connection connection = connection(url)) {
            canonical = insertCanonicalFixture(connection, "fresh");
        }

        BimLwV2PublicationRepository repository = repository(url);
        long jobId = repository.createOrFindJob(jobCommand(canonical, "fresh-job"));
        assertThat(repository.createOrFindJob(jobCommand(canonical, "fresh-job")))
            .isEqualTo(jobId);
        assertThat(repository.createOrFindJob(jobCommand(canonical, "same-target-new-key")))
            .isEqualTo(jobId);
        assertThatThrownBy(() -> repository.createOrFindJob(jobCommand(
            canonical,
            "fresh-job",
            PACKAGE_SCHEMA_VERSION,
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            digest("same-key-different-target")
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("desired target");
        long schemaChangedJobId = repository.createOrFindJob(jobCommand(
            canonical,
            "schema-changed-job",
            "bim-lw-artifact-set/3",
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            DESIRED_CONFIG_HASH
        ));
        long workerChangedJobId = repository.createOrFindJob(jobCommand(
            canonical,
            "worker-changed-job",
            PACKAGE_SCHEMA_VERSION,
            "worker-build-next",
            DESIRED_CONVERTER_VERSION,
            DESIRED_CONFIG_HASH
        ));
        long configChangedJobId = repository.createOrFindJob(jobCommand(
            canonical,
            "config-changed-job",
            PACKAGE_SCHEMA_VERSION,
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            digest("desired-config-next")
        ));
        long converterChangedJobId = repository.createOrFindJob(jobCommand(
            canonical,
            "converter-changed-job",
            PACKAGE_SCHEMA_VERSION,
            DESIRED_WORKER_BUILD_ID,
            "converter-0.2-test",
            DESIRED_CONFIG_HASH
        ));
        assertThat(List.of(
            schemaChangedJobId,
            workerChangedJobId,
            configChangedJobId,
            converterChangedJobId
        ))
            .doesNotContain(jobId)
            .doesNotHaveDuplicates();

        assertThatThrownBy(() -> repository.startAttempt(attemptCommand(
            jobId,
            "OPEN_IFC",
            "mismatched-worker",
            "worker-build-other",
            DESIRED_CONVERTER_VERSION,
            DESIRED_CONFIG_HASH
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("desired job target");

        var firstAttempt = repository.startAttempt(attemptCommand(jobId, "attempt-1"));
        assertThatThrownBy(() -> repository.startAttempt(attemptCommand(jobId, "parallel")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("active attempt");

        long firstSet;
        try (Connection connection = connection(url)) {
            assertSqlRejected(connection, activeAttemptSql(jobId, 99, "parallel-direct"));
            firstSet = insertArtifactSet(
                connection, canonical, jobId, firstAttempt.attemptId(), "set-one", true
            );
            assertSqlRejected(connection, slotSql(
                firstSet, "MANIFEST", insertStorageObject(connection, "manifest-slot", digest("x"), 1),
                digest("x"), 1
            ));
            assertSqlRejected(connection, projectionRowSql(
                firstSet, canonical, "local-1", "IFC", "source-other"
            ));
            assertSqlRejected(connection, projectionRowSql(
                firstSet, canonical, "local-other", "IFC", "source-1"
            ));
            CanonicalFixture foreignScope = insertCanonicalFixture(connection, "foreign-scope");
            assertSqlRejected(connection, projectionRowSql(
                firstSet, foreignScope, "foreign-local", "IFC", "foreign-source"
            ));
            long foreignIdentityId = insertComponentIdentity(
                connection, foreignScope, "foreign-identity"
            );
            assertSqlRejected(connection, mappedProjectionRowSql(
                firstSet,
                canonical,
                foreignIdentityId,
                "mapped-foreign-local",
                "foreign-identity-source"
            ));
            assertSqlRejected(connection, collabPointerSql(firstSet, canonical));
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING'
                WHERE id = %d
                """.formatted(firstAttempt.attemptId()));
        }

        var firstPublication = repository.publishVisualReady(new PublishReadyCommand(
            firstSet,
            firstAttempt.attemptId(),
            firstAttempt.leaseEpoch(),
            digest("attempt-1-fence"),
            UUID.randomUUID().toString(),
            "ready:" + firstSet
        ));
        assertThat(firstPublication.currentArtifactSetId()).isEqualTo(firstSet);
        assertThat(firstPublication.previousArtifactSetId()).isNull();
        assertThat(firstPublication.pointerEpoch()).isEqualTo(1);

        var duplicatePublication = repository.publishVisualReady(new PublishReadyCommand(
            firstSet,
            firstAttempt.attemptId(),
            firstAttempt.leaseEpoch(),
            digest("attempt-1-fence"),
            UUID.randomUUID().toString(),
            "ready:" + firstSet
        ));
        assertThat(duplicatePublication).isEqualTo(firstPublication);

        var secondAttempt = repository.startAttempt(attemptCommand(
            jobId, "BLENDER_FALLBACK", "attempt-2"
        ));
        long secondSet;
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT provider_id
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                """.formatted(secondAttempt.attemptId()))).isEqualTo("BLENDER_FALLBACK");
            secondSet = insertArtifactSet(
                connection, canonical, jobId, secondAttempt.attemptId(), "set-two", true
            );
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING'
                WHERE id = %d
                """.formatted(secondAttempt.attemptId()));
        }

        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            secondSet,
            secondAttempt.attemptId(),
            secondAttempt.leaseEpoch(),
            digest("attempt-2-fence"),
            UUID.randomUUID().toString(),
            "ready:" + firstSet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("idempotency key");

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT current_artifact_set_id
                FROM visualization_bim_lw_ready_pointers
                WHERE readiness_level = 'VISUAL'
                """)).isEqualTo(firstSet);
            assertThat(queryString(connection, """
                SELECT status
                FROM visualization_bim_lw_artifact_sets
                WHERE id = %d
                """.formatted(secondSet))).isEqualTo("STAGING");
        }

        var secondPublication = repository.publishVisualReady(new PublishReadyCommand(
            secondSet,
            secondAttempt.attemptId(),
            secondAttempt.leaseEpoch(),
            digest("attempt-2-fence"),
            UUID.randomUUID().toString(),
            "ready:" + secondSet
        ));
        assertThat(secondPublication.currentArtifactSetId()).isEqualTo(secondSet);
        assertThat(secondPublication.previousArtifactSetId()).isEqualTo(firstSet);
        assertThat(secondPublication.pointerEpoch()).isEqualTo(2);

        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            firstSet,
            firstAttempt.attemptId(),
            firstAttempt.leaseEpoch(),
            digest("attempt-1-fence"),
            UUID.randomUUID().toString(),
            "late:" + firstSet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Late BIM-LW attempt");

        var thirdAttempt = repository.startAttempt(attemptCommand(jobId, "attempt-3"));
        long incompleteSet;
        try (Connection connection = connection(url)) {
            incompleteSet = insertArtifactSet(
                connection, canonical, jobId, thirdAttempt.attemptId(), "set-incomplete", false
            );
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING'
                WHERE id = %d
                """.formatted(thirdAttempt.attemptId()));
        }
        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            incompleteSet,
            thirdAttempt.attemptId(),
            thirdAttempt.leaseEpoch(),
            digest("attempt-3-fence"),
            UUID.randomUUID().toString(),
            "ready:" + incompleteSet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("exactly eight slots");

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    current_artifact_set_id, ':', previous_artifact_set_id, ':', pointer_epoch
                )
                FROM visualization_bim_lw_ready_pointers
                WHERE readiness_level = 'VISUAL'
                """)).isEqualTo(secondSet + ":" + firstSet + ":2");
            assertThat(queryString(connection, """
                SELECT status
                FROM visualization_bim_lw_artifact_sets
                WHERE id = %d
                """.formatted(incompleteSet))).isEqualTo("STAGING");
            assertThat(queryString(connection, """
                SELECT status
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                """.formatted(thirdAttempt.attemptId()))).isEqualTo("PUBLISHING");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_outbox
                WHERE event_type = 'BIM_VISUAL_READY'
                """)).isEqualTo(2);
            assertSqlRejected(connection, duplicateOutboxSql(secondSet, canonical));
            assertSqlRejected(connection, invalidComponentCodeSql(canonical));
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'RETRYABLE_FAILED', finished_at = NOW(),
                    lease_owner = NULL, lease_expires_at = NULL
                WHERE id = %d
                """.formatted(thirdAttempt.attemptId()));
        }

        var expiredAttempt = repository.startAttempt(attemptCommand(jobId, "attempt-expired"));
        long expiredSet;
        try (Connection connection = connection(url)) {
            expiredSet = insertArtifactSet(
                connection, canonical, jobId, expiredAttempt.attemptId(), "set-expired", true
            );
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING', lease_expires_at = DATE_SUB(NOW(), INTERVAL 1 SECOND)
                WHERE id = %d
                """.formatted(expiredAttempt.attemptId()));
        }
        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            expiredSet,
            expiredAttempt.attemptId(),
            expiredAttempt.leaseEpoch(),
            digest("attempt-expired-fence"),
            UUID.randomUUID().toString(),
            "ready:" + expiredSet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease expired");

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT status
                FROM visualization_bim_lw_artifact_sets
                WHERE id = %d
                """.formatted(expiredSet))).isEqualTo("STAGING");
            assertThat(queryLong(connection, """
                SELECT current_artifact_set_id
                FROM visualization_bim_lw_ready_pointers
                WHERE readiness_level = 'VISUAL'
                """)).isEqualTo(secondSet);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_UPGRADE_URL", matches = ".+")
    void v67ToV68PreservesCanonicalBindingsAndHistoricalAttemptFacts() throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_UPGRADE_URL");
        migrate(url, "67");

        CanonicalFixture fixture;
        long legacyJobId;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "upgrade");
            legacyJobId = insertLegacyV67Job(connection, fixture, "legacy-upgrade-job");
            insertLegacyV67Attempt(
                connection,
                legacyJobId,
                1,
                "OPEN_IFC",
                DESIRED_WORKER_BUILD_ID,
                "open-ifc-legacy",
                DESIRED_CONFIG_HASH
            );
            insertLegacyV67Attempt(
                connection,
                legacyJobId,
                2,
                "BLENDER_FALLBACK",
                "historical-worker-other",
                "blender-legacy",
                digest("historical-config-other")
            );
        }
        String before = canonicalSnapshot(url, fixture);

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(canonicalSnapshot(connection, fixture)).isEqualTo(before);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '68' AND success = 1
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_jobs
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers
                """)).isZero();
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    desired_worker_build_id, ':', desired_converter_version, ':',
                    desired_config_hash, ':', status
                )
                FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(legacyJobId))).isEqualTo(
                    DESIRED_WORKER_BUILD_ID
                        + ":legacy-v67-unbound:"
                        + DESIRED_CONFIG_HASH
                        + ":SUPERSEDED"
                );
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE job_id = %d
                  AND converter_version = 'legacy-v67-unbound'
                """.formatted(legacyJobId))).isEqualTo(2);
            assertThat(queryInt(connection, """
                SELECT COUNT(DISTINCT CONCAT(worker_build_id, ':', config_digest))
                FROM visualization_bim_lw_attempts
                WHERE job_id = %d
                """.formatted(legacyJobId))).isEqualTo(2);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_INVALID_UPGRADE_URL", matches = ".+")
    void v67ToV68FailsClosedWhenProjectionIdentityBelongsToAnotherModel()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_INVALID_UPGRADE_URL");
        migrate(url, "67");

        try (Connection connection = connection(url)) {
            CanonicalFixture artifactScope = insertCanonicalFixture(
                connection, "invalid-artifact-scope"
            );
            CanonicalFixture identityScope = insertCanonicalFixture(
                connection, "invalid-identity-scope"
            );
            long jobId = insertLegacyV67Job(
                connection, artifactScope, "invalid-upgrade-job"
            );
            long attemptId = insertLegacyV67Attempt(
                connection,
                jobId,
                1,
                "OPEN_IFC",
                DESIRED_WORKER_BUILD_ID,
                "open-ifc-legacy",
                DESIRED_CONFIG_HASH
            );
            long artifactSetId = insertLegacyV67ArtifactSet(
                connection, artifactScope, jobId, attemptId, "invalid-upgrade-set"
            );
            long foreignIdentityId = insertComponentIdentity(
                connection, identityScope, "invalid-upgrade-identity"
            );
            execute(connection, """
                INSERT INTO visualization_bim_lw_component_projection_rows (
                    artifact_set_id, component_local_id, source_system,
                    source_stable_id, component_identity_id, mapping_status
                ) VALUES (
                    %d, 'cross-model-local', 'IFC',
                    'cross-model-source', %d, 'MAPPED'
                )
                """.formatted(artifactSetId, foreignIdentityId));
        }

        assertThatThrownBy(() -> migrate(url, null))
            .isInstanceOf(RuntimeException.class);

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '68' AND success = 1
                """)).isZero();
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_component_projection_rows
                WHERE component_local_id = 'cross-model-local'
                """)).isEqualTo(1);
        }
    }

    private static BimLwV2PublicationRepository repository(String url) {
        var dataSource = new DriverManagerDataSource(
            url,
            requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
            requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
        );
        return new BimLwV2PublicationRepository(
            new NamedParameterJdbcTemplate(dataSource),
            new DataSourceTransactionManager(dataSource)
        );
    }

    private static CreateJobCommand jobCommand(CanonicalFixture fixture, String seed) {
        return jobCommand(
            fixture,
            seed,
            PACKAGE_SCHEMA_VERSION,
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            DESIRED_CONFIG_HASH
        );
    }

    private static CreateJobCommand jobCommand(
        CanonicalFixture fixture,
        String seed,
        String packageSchemaVersion,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash
    ) {
        return new CreateJobCommand(
            digest(seed),
            fixture.projectId(),
            fixture.modelId(),
            fixture.fileId(),
            fixture.revisionId(),
            fixture.revisionObjectId(),
            fixture.sourceObjectVersionId(),
            "BIM_VIEW",
            packageSchemaVersion,
            desiredWorkerBuildId,
            desiredConverterVersion,
            desiredConfigHash,
            fixture.sourceChecksum(),
            fixture.sourceSize(),
            "application/x-step"
        );
    }

    private static StartAttemptCommand attemptCommand(long jobId, String seed) {
        return attemptCommand(jobId, "OPEN_IFC", seed);
    }

    private static StartAttemptCommand attemptCommand(
        long jobId,
        String providerId,
        String seed
    ) {
        return attemptCommand(
            jobId,
            providerId,
            seed,
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            DESIRED_CONFIG_HASH
        );
    }

    private static StartAttemptCommand attemptCommand(
        long jobId,
        String providerId,
        String seed,
        String workerBuildId,
        String converterVersion,
        String configHash
    ) {
        return new StartAttemptCommand(
            jobId,
            providerId,
            workerBuildId,
            converterVersion,
            "provider-0.1-test",
            configHash,
            digest(seed + "-fence"),
            "isolated-worker",
            300
        );
    }

    private static long insertLegacyV67Job(
        Connection connection,
        CanonicalFixture fixture,
        String seed
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_jobs (
                job_key, project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                desired_profile, package_schema_version,
                source_checksum, source_size_bytes, source_mime_type
            ) VALUES (
                '%s', %d, %d, %d, %d, %d, %d,
                'BIM_VIEW', '%s', '%s', %d, 'application/x-step'
            )
            """.formatted(
                digest(seed),
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                fixture.revisionId(),
                fixture.revisionObjectId(),
                fixture.sourceObjectVersionId(),
                PACKAGE_SCHEMA_VERSION,
                fixture.sourceChecksum(),
                fixture.sourceSize()
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertLegacyV67Attempt(
        Connection connection,
        long jobId,
        int attemptNo,
        String providerId,
        String workerBuildId,
        String providerVersion,
        String configDigest
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_attempts (
                job_id, attempt_no, provider_id, worker_build_id,
                provider_version, config_digest, status,
                lease_epoch, fencing_token, finished_at
            ) VALUES (
                %d, %d, '%s', '%s', '%s', '%s', 'FINAL_FAILED',
                1, '%s', NOW()
            )
            """.formatted(
                jobId,
                attemptNo,
                providerId,
                workerBuildId,
                providerVersion,
                configDigest,
                digest(jobId + ":" + attemptNo + ":legacy-fence")
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertLegacyV67ArtifactSet(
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

    private static long insertArtifactSet(
        Connection connection,
        CanonicalFixture canonical,
        long jobId,
        long attemptId,
        String seed,
        boolean complete
    ) throws SQLException {
        String manifestChecksum = digest(seed + "-manifest");
        long manifestObjectId = insertStorageObject(
            connection, seed + "-manifest", manifestChecksum, 512
        );
        String setDigest = digest(seed + "-set");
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
                setDigest,
                manifestObjectId,
                manifestChecksum
            ));
        long artifactSetId = queryLong(connection, "SELECT LAST_INSERT_ID()");
        int slotsToInsert = complete ? SLOT_CODES.size() : SLOT_CODES.size() - 1;
        for (int index = 0; index < slotsToInsert; index++) {
            String slotCode = SLOT_CODES.get(index);
            String checksum = digest(seed + "-" + slotCode);
            long size = 100 + index;
            long objectId = insertStorageObject(
                connection, seed + "-" + slotCode, checksum, size
            );
            execute(connection, slotSql(artifactSetId, slotCode, objectId, checksum, size));
        }
        execute(connection, projectionRowSql(
            artifactSetId, canonical, "local-1", "IFC", "source-1"
        ));
        execute(connection, projectionRowSql(
            artifactSetId, canonical, "local-2", "IFC", "source-2"
        ));
        execute(connection, """
            INSERT INTO visualization_bim_lw_component_projection_headers (
                artifact_set_id, projection_version, artifact_set_digest, row_count,
                component_index_digest, properties_digest, relations_digest,
                status, completed_at
            ) VALUES (
                %d, 'projection/1', '%s', 2,
                '%s', '%s', '%s', 'COMPLETE', NOW()
            )
            """.formatted(
                artifactSetId,
                setDigest,
                digest(seed + "-COMPONENT_INDEX"),
                digest(seed + "-PROPERTIES"),
                digest(seed + "-RELATIONS")
            ));
        return artifactSetId;
    }

    private static String slotSql(
        long artifactSetId,
        String slotCode,
        long objectId,
        String checksum,
        long size
    ) {
        return """
            INSERT INTO visualization_bim_lw_artifact_slots (
                artifact_set_id, slot_code, storage_object_id,
                checksum, size_bytes, content_type,
                verification_status, verified_at
            ) VALUES (
                %d, '%s', %d, '%s', %d,
                'application/octet-stream', 'VERIFIED', NOW()
            )
            """.formatted(artifactSetId, slotCode, objectId, checksum, size);
    }

    private static String projectionRowSql(
        long artifactSetId,
        CanonicalFixture scope,
        String localId,
        String sourceSystem,
        String sourceStableId
    ) {
        return """
            INSERT INTO visualization_bim_lw_component_projection_rows (
                artifact_set_id, project_id, model_id, file_id,
                component_local_id, source_system,
                source_stable_id, mapping_status
            ) VALUES (%d, %d, %d, %d, '%s', '%s', '%s', 'UNMAPPED')
            """.formatted(
                artifactSetId,
                scope.projectId(),
                scope.modelId(),
                scope.fileId(),
                localId,
                sourceSystem,
                sourceStableId
            );
    }

    private static String mappedProjectionRowSql(
        long artifactSetId,
        CanonicalFixture scope,
        long componentIdentityId,
        String localId,
        String sourceStableId
    ) {
        return """
            INSERT INTO visualization_bim_lw_component_projection_rows (
                artifact_set_id, project_id, model_id, file_id,
                component_local_id, source_system, source_stable_id,
                component_identity_id, mapping_status
            ) VALUES (
                %d, %d, %d, %d, '%s', 'IFC', '%s', %d, 'MAPPED'
            )
            """.formatted(
                artifactSetId,
                scope.projectId(),
                scope.modelId(),
                scope.fileId(),
                localId,
                sourceStableId,
                componentIdentityId
            );
    }

    private static String activeAttemptSql(long jobId, int attemptNo, String seed) {
        return """
            INSERT INTO visualization_bim_lw_attempts (
                job_id, attempt_no, provider_id, worker_build_id,
                converter_version, provider_version, config_digest,
                status, lease_epoch, fencing_token
            ) VALUES (
                %d, %d, 'OPEN_IFC', '%s', '%s', 'provider-0.1-test',
                '%s', 'RUNNING', 1, '%s'
            )
            """.formatted(
                jobId,
                attemptNo,
                DESIRED_WORKER_BUILD_ID,
                DESIRED_CONVERTER_VERSION,
                DESIRED_CONFIG_HASH,
                digest(seed + "-fence")
            );
    }

    private static long insertComponentIdentity(
        Connection connection,
        CanonicalFixture fixture,
        String seed
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_component_identities (
                project_id, model_id, file_id, source_system, source_stable_id,
                component_uuid, component_local_sequence, component_local_code,
                first_seen_revision_id, last_seen_revision_id
            ) VALUES (
                %d, %d, %d, 'IFC', '%s', '%s', 1, 'C000001', %d, %d
            )
            """.formatted(
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                seed,
                UUID.randomUUID(),
                fixture.revisionId(),
                fixture.revisionId()
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static String collabPointerSql(
        long artifactSetId,
        CanonicalFixture fixture
    ) {
        return """
            INSERT INTO visualization_bim_lw_ready_pointers (
                project_id, model_id, file_id, revision_id,
                source_object_version_id, desired_profile, readiness_level,
                current_artifact_set_id
            ) VALUES (
                %d, %d, %d, %d, %d, 'BIM_VIEW', 'COLLAB', %d
            )
            """.formatted(
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                fixture.revisionId(),
                fixture.sourceObjectVersionId(),
                artifactSetId
            );
    }

    private static String duplicateOutboxSql(long artifactSetId, CanonicalFixture fixture) {
        return """
            INSERT INTO visualization_bim_lw_outbox (
                event_id, idempotency_key, event_type, artifact_set_id,
                project_id, model_id, file_id, revision_id,
                source_object_version_id, desired_profile, payload_json
            ) VALUES (
                '%s', 'ready:%d', 'BIM_VISUAL_READY', %d,
                %d, %d, %d, %d, %d, 'BIM_VIEW', JSON_OBJECT('duplicate', true)
            )
            """.formatted(
                UUID.randomUUID(),
                artifactSetId,
                artifactSetId,
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                fixture.revisionId(),
                fixture.sourceObjectVersionId()
            );
    }

    private static String invalidComponentCodeSql(CanonicalFixture fixture) {
        return """
            INSERT INTO visualization_bim_lw_component_identities (
                project_id, model_id, file_id, source_system, source_stable_id,
                component_uuid, component_local_sequence, component_local_code,
                first_seen_revision_id, last_seen_revision_id
            ) VALUES (
                %d, %d, %d, 'IFC', 'invalid-code-source', '%s', 1, 'C/000001', %d, %d
            )
            """.formatted(
                fixture.projectId(),
                fixture.modelId(),
                fixture.fileId(),
                UUID.randomUUID(),
                fixture.revisionId(),
                fixture.revisionId()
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
                %d, 'bim-lw-v67://%s', '%s', 'READY'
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

    private static String canonicalSnapshot(String url, CanonicalFixture fixture)
        throws SQLException {
        try (Connection connection = connection(url)) {
            return canonicalSnapshot(connection, fixture);
        }
    }

    private static String canonicalSnapshot(Connection connection, CanonicalFixture fixture)
        throws SQLException {
        return queryString(connection, """
            SELECT CONCAT(
                file.id, ':', model.id, ':', revision.id, ':',
                version.id, ':', binding.id, ':', version.active, ':', binding.current_read
            )
            FROM data_file_resources file
            JOIN data_model_integrations model ON model.model_file_id = file.id
            JOIN data_file_revisions revision ON revision.file_id = file.id
            JOIN data_file_revision_objects binding ON binding.revision_id = revision.id
            JOIN data_file_object_versions version ON version.id = binding.object_version_id
            WHERE file.id = %d
              AND model.id = %d
              AND revision.id = %d
              AND version.id = %d
              AND binding.id = %d
            """.formatted(
                fixture.fileId(),
                fixture.modelId(),
                fixture.revisionId(),
                fixture.sourceObjectVersionId(),
                fixture.revisionObjectId()
            ));
    }

    private static void migrate(String url, String target) {
        var configuration = Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
                requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
            )
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(
            url,
            requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
            requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
        );
    }

    private static void assertSqlRejected(Connection connection, String sql) {
        assertThatThrownBy(() -> execute(connection, sql)).isInstanceOf(SQLException.class);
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
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getString(1);
        }
    }

    private static String digest(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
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
