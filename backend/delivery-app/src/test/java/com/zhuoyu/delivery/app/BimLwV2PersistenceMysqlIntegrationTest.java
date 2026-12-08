package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryRequest;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryResult;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptClaimRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.RenewLeaseCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.CreateJobCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.PublishReadyCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartAttemptCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RetryRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RolloutAdmissionRepository;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimLwV2IfcOnDemandNormalizationRepository;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.JdbcBimLwV2IfcOnDemandNormalizationRepository;
import com.zhuoyu.delivery.app.bimlw.BimLwV2SubmissionProperties;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2ProjectDashboardReader;
import com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwItemState;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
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
    private static final String PACKAGE_SCHEMA_VERSION = "bim-lw-artifact-set/3";
    private static final String DESIRED_WORKER_BUILD_ID = "worker-build-test";
    private static final String DESIRED_CONVERTER_VERSION = "converter-0.1-test";
    private static final String DESIRED_CONFIG_HASH = digest("desired-config");

    @Test
    @EnabledIfEnvironmentVariable(named = "MAC_LEGACY_IFC_FULL_MYSQL", matches = ".+")
    void verifiedLegacyAdmissionUsesOneRealConnectionAndRollsBackEveryRowOnFailure(@org.junit.jupiter.api.io.TempDir java.nio.file.Path work) throws Exception {
        String url = requiredEnvironment("MAC_LEGACY_IFC_FULL_MYSQL");
        String endpoint = requiredEnvironment("MAC_LEGACY_IFC_TEST_MINIO");
        assertThat(url).matches("jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]*/mac_legacy_ifc_full");
        assertThat(endpoint).matches("http://127\\.0\\.0\\.1:[1-9][0-9]*");
        boolean standardDocument = "1".equals(System.getenv("MAC_LEGACY_IFC_STANDARD_DOCUMENT"));
        String inputMime = standardDocument ? "application/ifc" : "text/plain";
        migrate(url, "120");
        migrate(url, standardDocument ? "122" : "121");
        var ds = dataSource(url);
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
        var named = new NamedParameterJdbcTemplate(ds);
        var manager = new DataSourceTransactionManager(ds);
        String password = "local-only-fixture-031";
        String bucket = "mac-legacy-ifc-full";
        String key = "legacy-transaction.ifc";
        byte[] body;
        try (var fixtureBytes = new org.springframework.core.io.ClassPathResource("bim/mac-legacy-selected.ifc").getInputStream()) {
            body = fixtureBytes.readAllBytes();
        }
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        var client = io.minio.MinioClient.builder().endpoint(endpoint).credentials("fixture", password).build();
        if (!client.bucketExists(io.minio.BucketExistsArgs.builder().bucket(bucket).build())) {
            client.makeBucket(io.minio.MakeBucketArgs.builder().bucket(bucket).build());
        }
        String etag = client.putObject(io.minio.PutObjectArgs.builder().bucket(bucket).object(key).contentType(inputMime)
            .stream(new java.io.ByteArrayInputStream(body), body.length, -1).build()).etag().replace("\"", "");
        CanonicalFixture fixture;
        RolloutFixture cohort;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "legacy-transaction");
            publishModelRevision(connection, fixture);
            cohort = approveProjectRollout(connection, fixture.projectId(), "legacy-transaction");
        }
        long project = fixture.projectId();
        jdbc.update("UPDATE core_projects SET asset_source='NAS_INITIALIZATION', status='ACTIVE', asset_status='ACTIVE' WHERE id=?", project);
        jdbc.update("INSERT INTO collab_project_spaces(project_id,initialized_by) VALUES(?,1) ON DUPLICATE KEY UPDATE status='ACTIVE'", project);
        jdbc.update("UPDATE data_project_storage_workspaces SET storage_mode='LEGACY_HYBRID',workspace_status='LEGACY_COMPATIBLE' WHERE project_id=?", project);
        jdbc.update("UPDATE data_file_resources SET mime_type=?,file_kind=?,process_status='PROCESSED',source_state='SOURCE_ACTIVE',size_bytes=?,checksum=? WHERE id=?",
            inputMime, standardDocument ? "DOCUMENT" : "MODEL", body.length, sha, fixture.fileId());
        jdbc.update("UPDATE data_file_revisions SET mime_type=?,size_bytes=?,checksum=? WHERE id=?", inputMime, body.length, sha, fixture.revisionId());
        jdbc.update("UPDATE data_file_object_versions SET content_type=?,size_bytes=?,checksum=? WHERE id=?", inputMime, body.length, sha, fixture.sourceObjectVersionId());
        jdbc.update("UPDATE data_storage_objects SET content_type=?,size_bytes=?,checksum=?,bucket=?,object_key=?,object_version=NULL,etag=? WHERE id=?",
            inputMime, body.length, sha, bucket, key, etag, fixture.sourceStorageObjectId());
        long employee = standardDocument ? 81001L : 1L;
        if (standardDocument) {
            jdbc.update("INSERT INTO core_users(id,username,password_hash,display_name,account_type) VALUES(?, 'fixture.ifc.employee','fixture-only','IFC fixture employee','COMPANY')", employee);
            assertThat(jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) SELECT ?,?,id FROM core_roles WHERE code='BIM_LEAD' AND deleted=0", employee, project)).isEqualTo(1);
            jdbc.update("INSERT INTO collab_project_members(project_id,user_id,member_type) VALUES(?,?,'INTERNAL')", project, employee);
        }
        var settings = new com.zhuoyu.delivery.datasteward.storage.StorageProperties();
        var provider = new com.zhuoyu.delivery.datasteward.storage.StorageProperties.ObjectStorageProvider();
        provider.setEndpoint(endpoint);
        provider.setEnabled(true);
        provider.setAccessKey("fixture");
        provider.setSecretKey(password);
        provider.setDefaultBucket(bucket);
        settings.setMinio(provider);
        var env = new org.springframework.mock.env.MockEnvironment();
        var values = Map.of("cohort-key",digest("legacy-transaction-cohort"), "cohort-version",Long.toString(cohort.cohortVersion()),
            "worker-build-id","sha256:"+"d".repeat(64), "converter-version","fixture", "config-digest","e".repeat(64),
            "lease-owner","fixture-mac", "cleanup-node-id-hash","f".repeat(64), "execution-enabled","true",
            "intake-enabled","true", "audited-project-pool","true");
        values.forEach((name,value) -> env.setProperty("delivery.bim-lw.mac-manual-route."+name,value));
        var source = new com.zhuoyu.delivery.app.bimlw.BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            project,fixture.fileId(),fixture.revisionId(),fixture.revisionObjectId(),fixture.sourceObjectVersionId(),sha,body.length);
        var storage = new com.zhuoyu.delivery.datasteward.storage.StorageService(settings, named);
        var scenario = com.zhuoyu.delivery.app.bimlw.MacLegacyIfcRealAdmissionFixture.prepare(named,manager,storage,env,employee,source,fixture.sourceStorageObjectId(),inputMime);
        var submit = scenario.submit();
        assertThatThrownBy(scenario.unauthorized()::run).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        jdbc.execute("CREATE TABLE legacy_test_tx_trace(kind VARCHAR(16), cid BIGINT) ENGINE=InnoDB");
        jdbc.execute("CREATE TRIGGER legacy_trace_file AFTER UPDATE ON data_file_resources FOR EACH ROW INSERT INTO legacy_test_tx_trace VALUES ('file', CONNECTION_ID())");
        jdbc.execute("CREATE TRIGGER legacy_trace_job AFTER INSERT ON visualization_bim_lw_jobs FOR EACH ROW INSERT INTO legacy_test_tx_trace VALUES ('job', CONNECTION_ID())");
        jdbc.execute("CREATE TRIGGER legacy_trace_admission AFTER INSERT ON visualization_bim_lw_rollout_admissions FOR EACH ROW INSERT INTO legacy_test_tx_trace VALUES ('admission', CONNECTION_ID())");
        jdbc.execute("CREATE TRIGGER legacy_inject_failure BEFORE INSERT ON visualization_bim_lw_rollout_admissions FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture fails after job'");
        assertThatThrownBy(submit::run).hasStackTraceContaining("fixture fails after job");
        jdbc.execute("DROP TRIGGER legacy_inject_failure");
        assertThat(jdbc.queryForObject("SELECT mime_type FROM data_file_resources WHERE id=?",String.class,fixture.fileId())).isEqualTo(inputMime);
        if (standardDocument) {
            assertThat(jdbc.queryForObject("SELECT file_kind FROM data_file_resources WHERE id=?",String.class,fixture.fileId())).isEqualTo("DOCUMENT");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_jobs",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_mac_legacy_ifc_evidence",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM legacy_test_tx_trace",Integer.class)).isZero();
        submit.run();
        assertThat(jdbc.queryForList("SELECT DISTINCT kind FROM legacy_test_tx_trace",String.class)).containsExactlyInAnyOrder("file","job","admission");
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT cid) FROM legacy_test_tx_trace",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_jobs WHERE status='PENDING'",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_rollout_admissions WHERE status='APPROVED'",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_mac_legacy_ifc_evidence",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_mac_legacy_ifc_evidence WHERE verified_by=? AND physical_mime=?",Integer.class,employee,inputMime)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_attempts",Integer.class)).isZero();
        var pending = scenario.queue().next().orElseThrow().identity();
        assertThat(pending.revisionId()).isEqualTo(fixture.revisionId());
        assertThat(pending.sourceChecksum()).isEqualTo(sha);
        scenario.replay().run();
        assertThat(scenario.queue().next().orElseThrow().identity().jobId()).isEqualTo(pending.jobId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_rollout_admissions",Integer.class)).isEqualTo(1);
        try (var channel = java.nio.channels.FileChannel.open(work.resolve("executor.lock"),
            java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
            var slot = channel.tryLock()) {
            assertThat(slot).isNotNull();
            var claim = scenario.claim().apply(() -> {
                if (!slot.isValid()) throw new IllegalStateException("fixture slot released");
            }).orElseThrow();
            assertThat(scenario.queue().next()).isEmpty();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_attempts WHERE active_job_id=? AND id=?",
                Integer.class, pending.jobId(), claim.attemptId())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_worker_attempt_bindings", Integer.class)).isZero();
            try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
                context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "fixture-grant-only", Map.of("delivery.bim-lw.mac-worker.enabled","true")));
                context.registerBean(NamedParameterJdbcTemplate.class, () -> named);
                context.registerBean(org.springframework.transaction.PlatformTransactionManager.class, () -> manager);
                context.registerBean(com.zhuoyu.delivery.datasteward.storage.StorageProperties.class, () -> settings);
                context.register(com.zhuoyu.delivery.datasteward.storage.StorageService.class,
                    com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantWorkerConfiguration.class);
                context.refresh();
                var issuer = context.getBean(com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer.class);
                var grant = issuer.issue(new com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim(
                    claim.attemptId(),pending.jobId(),claim.leaseEpoch(),"a".repeat(64)));
                var materializer = new com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializer(
                    context.getBean(com.zhuoyu.delivery.datasteward.storage.StorageService.class));
                var attemptRoot = work.resolve("source-private");
                try (var materialized = materializer.materialize(grant, attemptRoot, () -> {
                    if (!slot.isValid()) throw new IllegalStateException("fixture slot released");
                })) {
                    assertThat(materialized.localSourceIdentity().checksum()).isEqualTo(sha);
                    assertThat(java.nio.file.Files.readAllBytes(materialized.path())).containsExactly(body);
                    String parserImage = System.getenv("MAC_LEGACY_IFC_TEST_IFC_IMAGE");
                    if (parserImage != null) {
                        assertThat(parserImage).matches("[A-Za-z0-9./:_-]+@sha256:[0-9a-f]{64}");
                        var parser = new ProcessBuilder("docker", "run", "--rm", "--pull", "never", "--network", "none",
                            "--read-only", "--tmpfs", "/tmp:rw,nosuid,noexec,size=32m", "--cap-drop", "ALL",
                            "--security-opt", "no-new-privileges", "--cpus", "1", "--memory", "2048m",
                            "--mount", "type=bind,src=" + materialized.path() + ",dst=/fixture.ifc,readonly",
                            "--entrypoint", "python3", parserImage, "-c",
                            "import ifcopenshell; m=ifcopenshell.open('/fixture.ifc'); assert m.schema=='IFC4' and len(m.by_type('IfcBuildingElementProxy'))==1; print(ifcopenshell.version, m.schema, len(list(m)))")
                            .redirectErrorStream(true).start();
                        try {
                            assertThat(parser.waitFor(30, TimeUnit.SECONDS)).isTrue();
                            assertThat(parser.exitValue()).isZero();
                            assertThat(new String(parser.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip())
                                .isEqualTo("0.8.5 IFC4 20");
                        } finally {
                            if (parser.isAlive()) parser.destroyForcibly().waitFor();
                        }
                    }
                }
                assertThat(java.nio.file.Files.exists(attemptRoot)).isFalse();
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_FRESH_URL", matches = ".+")
    void freshV1ToV69EnforcesScopedPublicationAndProviderNeutralDesiredTarget()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_FRESH_URL");
        migrate(url, "69");

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '69' AND success = 1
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
                    'desired_config_hash',
                    'target_generation'
                  )
                """)).isEqualTo(4);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'visualization_bim_lw_ready_pointers'
                  AND column_name = 'current_target_generation'
                """)).isEqualTo(1);
        }

        migrate(url, "70");
        migrate(url, "84");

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
            .hasMessageContaining("not startable");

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
            execute(connection, """
                UPDATE data_storage_objects object
                JOIN visualization_bim_lw_artifact_sets artifact
                  ON artifact.manifest_storage_object_id = object.id
                SET object.migration_status = 'STAGED'
                WHERE artifact.id = %d
                """.formatted(firstSet));
        }

        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            firstSet,
            firstAttempt.attemptId(),
            firstAttempt.leaseEpoch(),
            digest("attempt-1-fence"),
            UUID.randomUUID().toString(),
            "ready:" + firstSet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("MANIFEST storage evidence is not exact");

        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE data_storage_objects object
                JOIN visualization_bim_lw_artifact_sets artifact
                  ON artifact.manifest_storage_object_id = object.id
                SET object.migration_status = 'COMPLETED'
                WHERE artifact.id = %d
                """.formatted(firstSet));
            execute(connection, """
                UPDATE data_storage_objects object
                JOIN visualization_bim_lw_artifact_slots slot
                  ON slot.storage_object_id = object.id
                SET object.migration_status = 'STAGED'
                WHERE slot.artifact_set_id = %d
                  AND slot.slot_code = 'PREVIEW_IMAGE'
                """.formatted(firstSet));
        }

        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            firstSet,
            firstAttempt.attemptId(),
            firstAttempt.leaseEpoch(),
            digest("attempt-1-fence"),
            UUID.randomUUID().toString(),
            "ready:" + firstSet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("PREVIEW_IMAGE storage evidence is not exact");

        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE data_storage_objects object
                JOIN visualization_bim_lw_artifact_slots slot
                  ON slot.storage_object_id = object.id
                SET object.migration_status = 'COMPLETED'
                WHERE slot.artifact_set_id = %d
                """.formatted(firstSet));
        }

        String firstReadyEventId = UUID.randomUUID().toString();
        var firstPublication = repository.publishVisualReady(new PublishReadyCommand(
            firstSet,
            firstAttempt.attemptId(),
            firstAttempt.leaseEpoch(),
            digest("attempt-1-fence"),
            firstReadyEventId,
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
            firstReadyEventId,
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
            .hasMessageContaining("outbox already exists");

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
                """.formatted(secondSet))).isEqualTo("VALIDATING");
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
                """.formatted(incompleteSet))).isEqualTo("VALIDATING");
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
            execute(connection, """
                UPDATE visualization_bim_lw_jobs
                SET status = 'RETRYABLE_FAILED'
                WHERE id = %d
                """.formatted(jobId));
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
                """.formatted(expiredSet))).isEqualTo("VALIDATING");
            assertThat(queryLong(connection, """
                SELECT current_artifact_set_id
                FROM visualization_bim_lw_ready_pointers
                WHERE readiness_level = 'VISUAL'
                """)).isEqualTo(secondSet);
        }

        // Different desired targets are independent generations. This is
        // checked after the publication workflow because creating a newer
        // target intentionally supersedes the previously executable job.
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
            workerChangedJobId,
            configChangedJobId,
            converterChangedJobId
        ))
            .doesNotContain(jobId)
            .doesNotHaveDuplicates();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_GENERATION_URL", matches = ".+")
    void v69OrdersReadyAcrossTargetsAndSupersedesEveryActiveHistoricalAttempt()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_GENERATION_URL");
        migrate(url, "69");
        migrate(url, "70");
        migrate(url, "84");

        CanonicalFixture canonical;
        try (Connection connection = connection(url)) {
            canonical = insertCanonicalFixture(connection, "target-generation");
        }
        BimLwV2PublicationRepository repository = repository(url);
        long oldJobId = repository.createOrFindJob(jobCommand(canonical, "old-target"));

        for (int attemptNo = 1; attemptNo < 5; attemptNo++) {
            var failed = repository.startAttempt(attemptCommand(
                oldJobId, "old-attempt-" + attemptNo
            ));
            assertThat(failed.attemptNo()).isEqualTo(attemptNo);
            try (Connection connection = connection(url)) {
                execute(connection, """
                    UPDATE visualization_bim_lw_attempts
                    SET status = 'RETRYABLE_FAILED', finished_at = NOW(),
                        lease_owner = NULL, lease_expires_at = NULL
                    WHERE id = %d
                    """.formatted(failed.attemptId()));
                execute(connection, """
                    UPDATE visualization_bim_lw_jobs
                    SET status = 'RETRYABLE_FAILED'
                    WHERE id = %d
                    """.formatted(oldJobId));
            }
        }

        var oldReadyAttempt = repository.startAttempt(attemptCommand(
            oldJobId, "old-attempt-5"
        ));
        assertThat(oldReadyAttempt.attemptNo()).isEqualTo(5);
        long oldReadySet;
        try (Connection connection = connection(url)) {
            oldReadySet = insertArtifactSet(
                connection,
                canonical,
                oldJobId,
                oldReadyAttempt.attemptId(),
                "old-ready-set",
                true
            );
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING'
                WHERE id = %d
                """.formatted(oldReadyAttempt.attemptId()));
        }
        repository.publishVisualReady(new PublishReadyCommand(
            oldReadySet,
            oldReadyAttempt.attemptId(),
            oldReadyAttempt.leaseEpoch(),
            digest("old-attempt-5-fence"),
            UUID.randomUUID().toString(),
            "ready:" + oldReadySet
        ));

        var lateOldAttempt = repository.startAttempt(attemptCommand(
            oldJobId, "old-attempt-6"
        ));
        assertThat(lateOldAttempt.attemptNo()).isEqualTo(6);
        long lateOldSet;
        try (Connection connection = connection(url)) {
            lateOldSet = insertArtifactSet(
                connection,
                canonical,
                oldJobId,
                lateOldAttempt.attemptId(),
                "late-old-set",
                true
            );
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING'
                WHERE id = %d
                """.formatted(lateOldAttempt.attemptId()));
        }

        String nextConfigHash = digest("desired-config-generation-2");
        long newJobId = repository.createOrFindJob(jobCommand(
            canonical,
            "new-target",
            PACKAGE_SCHEMA_VERSION,
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            nextConfigHash
        ));
        assertThat(newJobId).isNotEqualTo(oldJobId);

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(status, ':', target_generation)
                FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(oldJobId))).isEqualTo("SUPERSEDED:1");
            assertThat(queryString(connection, """
                SELECT CONCAT(status, ':', target_generation)
                FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(newJobId))).isEqualTo("PENDING:2");
            assertThat(queryString(connection, """
                SELECT status
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                """.formatted(lateOldAttempt.attemptId()))).isEqualTo("SUPERSEDED");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                  AND active_job_id IS NULL
                  AND lease_owner IS NULL
                  AND lease_expires_at IS NULL
                  AND finished_at IS NOT NULL
                """.formatted(lateOldAttempt.attemptId()))).isEqualTo(1);
        }
        assertThatThrownBy(() -> repository.startAttempt(attemptCommand(
            oldJobId, "superseded-must-not-start"
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("not startable");

        var newAttempt = repository.startAttempt(attemptCommand(
            newJobId,
            "OPEN_IFC",
            "new-attempt-1",
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            nextConfigHash
        ));
        assertThat(newAttempt.attemptNo()).isEqualTo(1);
        long newSet;
        try (Connection connection = connection(url)) {
            newSet = insertArtifactSet(
                connection,
                canonical,
                newJobId,
                newAttempt.attemptId(),
                "new-ready-set",
                true
            );
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING'
                WHERE id = %d
                """.formatted(newAttempt.attemptId()));
        }

        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            newSet,
            newAttempt.attemptId(),
            newAttempt.leaseEpoch(),
            digest("new-attempt-1-fence"),
            UUID.randomUUID().toString(),
            "ready:" + oldReadySet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("outbox already exists");
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    current_artifact_set_id, ':', current_target_generation, ':', pointer_epoch
                )
                FROM visualization_bim_lw_ready_pointers
                """)).isEqualTo(oldReadySet + ":1:1");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_artifact_sets WHERE id = %d
                """.formatted(newSet))).isEqualTo("VALIDATING");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_attempts WHERE id = %d
                """.formatted(newAttempt.attemptId()))).isEqualTo("PUBLISHING");
        }

        String newReadyEventId = UUID.randomUUID().toString();
        var newPublication = repository.publishVisualReady(new PublishReadyCommand(
            newSet,
            newAttempt.attemptId(),
            newAttempt.leaseEpoch(),
            digest("new-attempt-1-fence"),
            newReadyEventId,
            "ready:" + newSet
        ));
        assertThat(newPublication.currentArtifactSetId()).isEqualTo(newSet);
        assertThat(newPublication.previousArtifactSetId()).isEqualTo(oldReadySet);
        assertThat(newPublication.pointerEpoch()).isEqualTo(2);
        assertThat(repository.publishVisualReady(new PublishReadyCommand(
            newSet,
            newAttempt.attemptId(),
            newAttempt.leaseEpoch(),
            digest("new-attempt-1-fence"),
            newReadyEventId,
            "ready:" + newSet
        ))).isEqualTo(newPublication);

        // Reusing the original immutable job key remains bound to the old A
        // generation. A new job key may intentionally re-enable the same A
        // target as generation 3; it must not be collapsed onto generation 1.
        assertThat(repository.createOrFindJob(jobCommand(canonical, "old-target")))
            .isEqualTo(oldJobId);
        var lateNewAttempt = repository.startAttempt(attemptCommand(
            newJobId,
            "OPEN_IFC",
            "new-attempt-2",
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            nextConfigHash
        ));
        assertThat(lateNewAttempt.attemptNo()).isEqualTo(2);

        long rollbackJobId = repository.createOrFindJob(jobCommand(
            canonical, "rollback-to-original-target"
        ));
        assertThat(rollbackJobId)
            .isNotEqualTo(oldJobId)
            .isNotEqualTo(newJobId);
        assertThat(repository.createOrFindJob(jobCommand(canonical, "old-target")))
            .isEqualTo(oldJobId);
        assertThat(repository.createOrFindJob(jobCommand(
            canonical, "rollback-to-original-target"
        ))).isEqualTo(rollbackJobId);

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT GROUP_CONCAT(CONCAT(status, ':', target_generation)
                                    ORDER BY target_generation SEPARATOR ',')
                FROM visualization_bim_lw_jobs
                WHERE project_id = %d
                  AND model_id = %d
                  AND revision_id = %d
                  AND source_object_version_id = %d
                  AND desired_profile = 'BIM_VIEW'
                """.formatted(
                    canonical.projectId(),
                    canonical.modelId(),
                    canonical.revisionId(),
                    canonical.sourceObjectVersionId()
                ))).isEqualTo(
                    "SUPERSEDED:1,SUPERSEDED:2,PENDING:3"
                );
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                  AND status = 'SUPERSEDED'
                  AND active_job_id IS NULL
                  AND lease_owner IS NULL
                  AND lease_expires_at IS NULL
                  AND finished_at IS NOT NULL
                """.formatted(lateNewAttempt.attemptId()))).isEqualTo(1);
        }

        var rollbackAttempt = repository.startAttempt(attemptCommand(
            rollbackJobId, "rollback-attempt-1"
        ));
        assertThat(rollbackAttempt.attemptNo()).isEqualTo(1);
        long rollbackSet;
        try (Connection connection = connection(url)) {
            rollbackSet = insertArtifactSet(
                connection,
                canonical,
                rollbackJobId,
                rollbackAttempt.attemptId(),
                "rollback-ready-set",
                true
            );
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING'
                WHERE id = %d
                """.formatted(rollbackAttempt.attemptId()));
        }
        var rollbackPublication = repository.publishVisualReady(new PublishReadyCommand(
            rollbackSet,
            rollbackAttempt.attemptId(),
            rollbackAttempt.leaseEpoch(),
            digest("rollback-attempt-1-fence"),
            UUID.randomUUID().toString(),
            "ready:" + rollbackSet
        ));
        assertThat(rollbackPublication.currentArtifactSetId()).isEqualTo(rollbackSet);
        assertThat(rollbackPublication.previousArtifactSetId()).isEqualTo(newSet);
        assertThat(rollbackPublication.pointerEpoch()).isEqualTo(3);

        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE visualization_bim_lw_ready_pointers
                SET current_target_generation = 1
                WHERE current_artifact_set_id = %d
                """.formatted(rollbackSet));
        }
        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            rollbackSet,
            rollbackAttempt.attemptId(),
            rollbackAttempt.leaseEpoch(),
            digest("rollback-attempt-1-fence"),
            UUID.randomUUID().toString(),
            "ready:" + rollbackSet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("target generation");
        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE visualization_bim_lw_ready_pointers
                SET current_target_generation = 3
                WHERE current_artifact_set_id = %d
                """.formatted(rollbackSet));
        }

        assertThatThrownBy(() -> repository.publishVisualReady(new PublishReadyCommand(
            lateOldSet,
            lateOldAttempt.attemptId(),
            lateOldAttempt.leaseEpoch(),
            digest("old-attempt-6-fence"),
            UUID.randomUUID().toString(),
            "late:" + lateOldSet
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("not publishable");
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    current_artifact_set_id, ':', previous_artifact_set_id, ':',
                    current_target_generation, ':', pointer_epoch
                )
                FROM visualization_bim_lw_ready_pointers
                """)).isEqualTo(rollbackSet + ":" + newSet + ":3:3");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_artifact_sets WHERE id = %d
                """.formatted(lateOldSet))).isEqualTo("VALIDATING");
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_GENERATION_URL", matches = ".+")
    void v69SerializesAttemptStartAndConcurrentGenerationAllocation() throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_GENERATION_URL");
        migrate(url, "69");
        migrate(url, "84");

        CanonicalFixture startFixture;
        try (Connection connection = connection(url)) {
            startFixture = insertCanonicalFixture(connection, "start-generation-race");
        }
        DriverManagerDataSource coordinatedDataSource = dataSource(url);
        var coordinatedTemplate = new CanonicalLockCoordinatedJdbcTemplate(
            coordinatedDataSource,
            "bim-lw-start-race"
        );
        BimLwV2PublicationRepository repository = new BimLwV2PublicationRepository(
            coordinatedTemplate,
            new DataSourceTransactionManager(coordinatedDataSource)
        );
        long oldJobId = repository.createOrFindJob(jobCommand(
            startFixture, "start-generation-old"
        ));

        Future<BimLwV2PublicationRepository.StartedAttempt> startFuture;
        Future<Long> createFuture;
        try (
            var startExecutor = Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "bim-lw-start-race")
            );
            var createExecutor = Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "bim-lw-create-race")
            )
        ) {
            startFuture = startExecutor.submit(() -> repository.startAttempt(
                attemptCommand(oldJobId, "start-generation-race-attempt")
            ));
            assertThat(coordinatedTemplate.awaitCanonicalLock(10, TimeUnit.SECONDS))
                .as("startAttempt must hold the canonical scope before locking the job")
                .isTrue();
            createFuture = createExecutor.submit(() -> repository.createOrFindJob(jobCommand(
                startFixture,
                "start-generation-new",
                PACKAGE_SCHEMA_VERSION,
                DESIRED_WORKER_BUILD_ID,
                DESIRED_CONVERTER_VERSION,
                digest("start-generation-new-config")
            )));
            Thread.sleep(300);
            assertThat(createFuture.isDone())
                .as("new generation must wait for the in-flight canonical start lock")
                .isFalse();
            coordinatedTemplate.releaseCanonicalLock();
            startFuture.get(15, TimeUnit.SECONDS);
            createFuture.get(15, TimeUnit.SECONDS);
        } finally {
            coordinatedTemplate.releaseCanonicalLock();
        }

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE job_id = %d
                  AND (
                    active_job_id IS NOT NULL
                    OR lease_owner IS NOT NULL
                    OR lease_expires_at IS NOT NULL
                    OR status IN (
                      'QUEUED', 'RUNNING', 'VALIDATING',
                      'PUBLISHING', 'OUTCOME_UNKNOWN'
                    )
                  )
                """.formatted(oldJobId))).isZero();
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(oldJobId))).isEqualTo("SUPERSEDED");
        }

        CanonicalFixture allocationFixture;
        try (Connection connection = connection(url)) {
            allocationFixture = insertCanonicalFixture(connection, "generation-allocation-race");
        }
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<Long> first = executor.submit(() -> {
                ready.countDown();
                go.await(10, TimeUnit.SECONDS);
                return repository.createOrFindJob(jobCommand(
                    allocationFixture,
                    "generation-allocation-a",
                    PACKAGE_SCHEMA_VERSION,
                    DESIRED_WORKER_BUILD_ID,
                    DESIRED_CONVERTER_VERSION,
                    digest("generation-allocation-a-config")
                ));
            });
            Future<Long> second = executor.submit(() -> {
                ready.countDown();
                go.await(10, TimeUnit.SECONDS);
                return repository.createOrFindJob(jobCommand(
                    allocationFixture,
                    "generation-allocation-b",
                    PACKAGE_SCHEMA_VERSION,
                    DESIRED_WORKER_BUILD_ID,
                    DESIRED_CONVERTER_VERSION,
                    digest("generation-allocation-b-config")
                ));
            });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS))
                .isNotEqualTo(second.get(15, TimeUnit.SECONDS));
        }
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT GROUP_CONCAT(target_generation ORDER BY target_generation)
                FROM visualization_bim_lw_jobs
                WHERE project_id = %d
                  AND model_id = %d
                  AND revision_id = %d
                  AND source_object_version_id = %d
                  AND desired_profile = 'BIM_VIEW'
                """.formatted(
                    allocationFixture.projectId(),
                    allocationFixture.modelId(),
                    allocationFixture.revisionId(),
                    allocationFixture.sourceObjectVersionId()
                ))).isEqualTo("1,2");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_jobs
                WHERE project_id = %d
                  AND model_id = %d
                  AND revision_id = %d
                  AND source_object_version_id = %d
                  AND desired_profile = 'BIM_VIEW'
                  AND status = 'PENDING'
                """.formatted(
                    allocationFixture.projectId(),
                    allocationFixture.modelId(),
                    allocationFixture.revisionId(),
                    allocationFixture.sourceObjectVersionId()
                ))).isEqualTo(1);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_UPGRADE_URL", matches = ".+")
    void v68ToV69BackfillsGenerationsAndSupersedesOnlyOldTargetActiveAttempts()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_UPGRADE_URL");
        migrate(url, "68");

        CanonicalFixture fixture;
        long oldJobId;
        long newJobId;
        long oldReadySetId;
        long oldActiveAttemptId;
        long newActiveAttemptId;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "upgrade");
            oldJobId = insertV68Job(
                connection,
                fixture,
                "v68-old-target",
                DESIRED_WORKER_BUILD_ID,
                DESIRED_CONVERTER_VERSION,
                DESIRED_CONFIG_HASH
            );
            long oldReadyAttemptId = insertV68Attempt(
                connection,
                oldJobId,
                5,
                "SUCCEEDED",
                "v68-old-ready",
                false
            );
            oldReadySetId = insertArtifactSet(
                connection,
                fixture,
                oldJobId,
                oldReadyAttemptId,
                "v68-old-ready-set",
                true
            );
            execute(connection, """
                UPDATE visualization_bim_lw_artifact_sets
                SET status = 'READY', ready_at = NOW()
                WHERE id = %d
                """.formatted(oldReadySetId));
            execute(connection, """
                UPDATE visualization_bim_lw_jobs SET status = 'READY' WHERE id = %d
                """.formatted(oldJobId));
            execute(connection, visualPointerSql(oldReadySetId, fixture));

            oldActiveAttemptId = insertV68Attempt(
                connection,
                oldJobId,
                6,
                "PUBLISHING",
                "v68-old-active",
                true
            );
            String newConfigHash = digest("v68-new-target-config");
            newJobId = insertV68Job(
                connection,
                fixture,
                "v68-new-target",
                DESIRED_WORKER_BUILD_ID,
                DESIRED_CONVERTER_VERSION,
                newConfigHash
            );
            newActiveAttemptId = insertV68Attempt(
                connection,
                newJobId,
                1,
                "RUNNING",
                "v68-new-active",
                true,
                newConfigHash
            );
            execute(connection, """
                UPDATE visualization_bim_lw_jobs SET status = 'RUNNING' WHERE id = %d
                """.formatted(newJobId));
        }
        String before = canonicalSnapshot(url, fixture);

        migrate(url, "69");

        try (Connection connection = connection(url)) {
            assertThat(canonicalSnapshot(connection, fixture)).isEqualTo(before);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '69' AND success = 1
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_jobs
                """)).isEqualTo(2);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers
                """)).isEqualTo(1);
            assertThat(queryString(connection, """
                SELECT CONCAT(status, ':', target_generation)
                FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(oldJobId))).isEqualTo("SUPERSEDED:1");
            assertThat(queryString(connection, """
                SELECT CONCAT(status, ':', target_generation)
                FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(newJobId))).isEqualTo("RUNNING:2");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                  AND status = 'SUPERSEDED'
                  AND active_job_id IS NULL
                  AND lease_owner IS NULL
                  AND lease_expires_at IS NULL
                  AND finished_at IS NOT NULL
                """.formatted(oldActiveAttemptId))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                  AND status = 'RUNNING'
                  AND active_job_id = %d
                  AND lease_owner = 'v68-upgrade-worker'
                  AND lease_expires_at IS NOT NULL
                """.formatted(newActiveAttemptId, newJobId))).isEqualTo(1);
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    current_artifact_set_id, ':', current_target_generation, ':', pointer_epoch
                )
                FROM visualization_bim_lw_ready_pointers
                """)).isEqualTo(oldReadySetId + ":1:1");
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_V70_URL", matches = ".+")
    void v69ToV70BindsOneOpaqueBatchPerAttemptAndPreservesHistoricalProjectionRows()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_V70_URL");
        migrate(url, "69");

        CanonicalFixture fixture;
        long jobId;
        long attemptId;
        long artifactSetId;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "v70-upgrade");
        }
        try (Connection connection = connection(url)) {
            jobId = insertV69Job(
                connection,
                fixture,
                "v70-upgrade-job",
                DESIRED_WORKER_BUILD_ID,
                DESIRED_CONVERTER_VERSION,
                DESIRED_CONFIG_HASH
            );
            attemptId = insertV68Attempt(
                connection,
                jobId,
                1,
                "RUNNING",
                "v70-upgrade-attempt",
                true
            );
            execute(connection, """
                UPDATE visualization_bim_lw_jobs
                SET status = 'RUNNING'
                WHERE id = %d
                """.formatted(jobId));
            artifactSetId = insertArtifactSet(
                connection,
                fixture,
                jobId,
                attemptId,
                "v70-upgrade-set",
                true
            );
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId))).isEqualTo(2);
        }

        migrate(url, "70");

        String batchDigest = digest("v70-upgrade-batch");
        String batchHandle = "bimbatch_" + batchDigest;
        String attemptHandle = "bimattempt_" + digest("v70-upgrade-attempt-handle");
        String idempotencyKey = "bimcmd_" + digest("v70-upgrade-command");
        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '70' AND success = 1
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = %d
                  AND component_name IS NULL
                  AND component_category IS NULL
                  AND component_type IS NULL
                  AND floor_name IS NULL
                """.formatted(artifactSetId))).isEqualTo(2);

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
            assertThat(queryString(connection, """
                SELECT CONCAT(batch_handle, ':', attempt_handle, ':', batch_digest)
                FROM visualization_bim_lw_attempt_artifact_batches
                WHERE attempt_id = %d AND job_id = %d
                """.formatted(attemptId, jobId))).isEqualTo(
                    batchHandle + ":" + attemptHandle + ":" + batchDigest
                );

            assertThatThrownBy(() -> execute(connection, """
                UPDATE visualization_bim_lw_component_projection_rows
                SET component_name = 'Wall'
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId)))
                .isInstanceOf(SQLException.class);
            execute(connection, """
                UPDATE visualization_bim_lw_component_projection_rows
                SET component_name = 'Wall', component_category = 'IfcWall'
                WHERE artifact_set_id = %d
                """.formatted(artifactSetId));
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = %d
                  AND component_name = 'Wall'
                  AND component_category = 'IfcWall'
                """.formatted(artifactSetId))).isEqualTo(2);

            assertThatThrownBy(() -> execute(connection, """
                UPDATE visualization_bim_lw_attempt_artifact_batches
                SET batch_digest = '%s'
                WHERE attempt_id = %d
                """.formatted(digest("v70-wrong-batch"), attemptId)))
                .isInstanceOf(SQLException.class);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_V70_LOCK_URL", matches = ".+")
    void v70DigestFirstIndexLocksOnlyTheResolvedPublicationBatch() throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_V70_LOCK_URL");
        migrate(url, "70");

        String targetDigest = digest("v70-target-publication-batch");
        long targetObjectId = 0;
        long unrelatedObjectId;
        try (Connection connection = connection(url)) {
            for (int index = 0; index < 256; index++) {
                insertPublicationStorageObject(
                    connection,
                    "v70-index-filler-" + index,
                    digest("v70-index-filler-digest-" + index)
                );
            }
            for (int slot = 0; slot < 9; slot++) {
                long inserted = insertPublicationStorageObject(
                    connection,
                    "v70-target-slot-" + slot,
                    targetDigest
                );
                if (targetObjectId == 0) targetObjectId = inserted;
            }
            unrelatedObjectId = insertPublicationStorageObject(
                connection,
                "v70-unrelated-batch",
                digest("v70-unrelated-publication-batch")
            );
            execute(connection, "ANALYZE TABLE data_storage_objects");
            assertThat(explainKey(connection, targetDigest))
                .isEqualTo("idx_storage_object_uri_digest_id");
        }

        try (
            Connection lockConnection = connection(url);
            var executor = Executors.newSingleThreadExecutor()
        ) {
            lockConnection.setAutoCommit(false);
            assertThat(lockPublicationBatch(lockConnection, targetDigest)).isEqualTo(9);

            try (Connection unrelatedConnection = connection(url)) {
                execute(unrelatedConnection, "SET SESSION innodb_lock_wait_timeout = 1");
                assertThat(executeUpdate(unrelatedConnection, """
                    UPDATE data_storage_objects
                    SET etag = 'unrelated-update'
                    WHERE id = %d
                    """.formatted(unrelatedObjectId))).isEqualTo(1);
            }

            long lockedTargetObjectId = targetObjectId;
            Future<Integer> blockedTargetUpdate = executor.submit(() -> {
                try (Connection targetConnection = connection(url)) {
                    execute(targetConnection, "SET SESSION innodb_lock_wait_timeout = 10");
                    return executeUpdate(targetConnection, """
                        UPDATE data_storage_objects
                        SET etag = 'target-update'
                        WHERE id = %d
                        """.formatted(lockedTargetObjectId));
                }
            });
            Thread.sleep(300);
            assertThat(blockedTargetUpdate.isDone())
                .as("the selected publication batch must remain row-locked")
                .isFalse();
            lockConnection.commit();
            assertThat(blockedTargetUpdate.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_CLAIM_URL", matches = ".+")
    void v83ClaimsOnePendingJobOnceAndRejectsStaleLifecycleTargets()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_CLAIM_URL");
        migrate(url, "83");
        migrate(url, "84");

        CanonicalFixture canonical;
        try (Connection connection = connection(url)) {
            canonical = insertCanonicalFixture(connection, "claim-race");
            publishModelRevision(connection, canonical);
        }
        BimLwV2PublicationRepository jobRepository = repository(url);
        long jobId = jobRepository.createOrFindJob(
            jobCommand(canonical, "claim-race-job")
        );
        try (Connection connection = connection(url)) {
            admitJob(connection, jobId, canonical, "claim-race-rollout");
        }

        DriverManagerDataSource firstDataSource = dataSource(url);
        var firstTemplate = new CanonicalLockCoordinatedJdbcTemplate(
            firstDataSource,
            "bim-lw-claim-race"
        );
        BimLwV2AttemptClaimRepository firstWorker = claimRepository(
            firstDataSource,
            firstTemplate
        );
        DriverManagerDataSource secondDataSource = dataSource(url);
        var secondTemplate = new ClaimSelectionObservedJdbcTemplate(
            secondDataSource
        );
        BimLwV2AttemptClaimRepository secondWorker = claimRepository(
            secondDataSource,
            secondTemplate
        );
        Future<List<BimLwV2AttemptClaimPort.ClaimedAttempt>> first;
        Future<List<BimLwV2AttemptClaimPort.ClaimedAttempt>> second;
        BimLwV2AttemptClaimPort.ClaimedAttempt winner;
        try (
            var firstExecutor = Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "bim-lw-claim-race")
            );
            var secondExecutor = Executors.newSingleThreadExecutor()
        ) {
            first = firstExecutor.submit(() ->
                firstWorker.claimPending(claimRequest("claim-worker-a"))
            );
            assertThat(firstTemplate.awaitCanonicalLock(10, TimeUnit.SECONDS))
                .as("first worker must hold the canonical target lock")
                .isTrue();
            second = secondExecutor.submit(() ->
                secondWorker.claimPending(claimRequest("claim-worker-b"))
            );
            assertThat(secondTemplate.awaitPendingSelection(10, TimeUnit.SECONDS))
                .as("second worker must observe the same still-pending job")
                .isTrue();
            assertThat(second.isDone())
                .as("second worker must wait for the canonical winner")
                .isFalse();
            firstTemplate.releaseCanonicalLock();

            List<BimLwV2AttemptClaimPort.ClaimedAttempt> claimed =
                new java.util.ArrayList<>();
            claimed.addAll(first.get(15, TimeUnit.SECONDS));
            claimed.addAll(second.get(15, TimeUnit.SECONDS));
            assertThat(claimed)
                .singleElement()
                .satisfies(attempt -> assertThat(attempt.claim().jobId())
                    .isEqualTo(jobId));
            winner = claimed.getFirst();
        } finally {
            firstTemplate.releaseCanonicalLock();
        }

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(jobId))).isEqualTo("RUNNING");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE job_id = %d AND status = 'RUNNING'
                """.formatted(jobId))).isEqualTo(1);
        }

        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'VALIDATING',
                    lease_expires_at = DATE_SUB(NOW(), INTERVAL 1 SECOND)
                WHERE id = %d AND job_id = %d
                """.formatted(winner.claim().attemptId(), jobId));
        }
        BimLwV2AttemptLifecycleRepository firstRecovery =
            lifecycleRepository(url);
        BimLwV2AttemptLifecycleRepository secondRecovery =
            lifecycleRepository(url);
        CountDownLatch recoveryReady = new CountDownLatch(2);
        CountDownLatch recoveryGo = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<Integer> recoveredFirst = executor.submit(() -> {
                recoveryReady.countDown();
                assertThat(recoveryGo.await(10, TimeUnit.SECONDS)).isTrue();
                return firstRecovery.recoverExpiredAttempts(1);
            });
            Future<Integer> recoveredSecond = executor.submit(() -> {
                recoveryReady.countDown();
                assertThat(recoveryGo.await(10, TimeUnit.SECONDS)).isTrue();
                return secondRecovery.recoverExpiredAttempts(1);
            });
            assertThat(recoveryReady.await(10, TimeUnit.SECONDS)).isTrue();
            recoveryGo.countDown();
            assertThat(
                recoveredFirst.get(15, TimeUnit.SECONDS)
                    + recoveredSecond.get(15, TimeUnit.SECONDS)
            ).isEqualTo(1);
        }

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    status, ':', lease_epoch, ':',
                    lease_owner IS NULL, ':', lease_expires_at IS NULL
                )
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                """.formatted(winner.claim().attemptId())))
                .isEqualTo("RETRYABLE_FAILED:2:1:1");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(jobId))).isEqualTo("PENDING");
        }
        assertThatThrownBy(() -> firstRecovery.renewLease(
            new RenewLeaseCommand(
                winner.claim(),
                winner.leaseOwner(),
                300L
            )
        )).isInstanceOf(IllegalStateException.class);

        List<BimLwV2AttemptClaimPort.ClaimedAttempt> retried =
            firstWorker.claimPending(claimRequest("claim-worker-retry"));
        assertThat(retried).singleElement();
        BimLwV2AttemptClaimPort.ClaimedAttempt publishing = retried.getFirst();
        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'PUBLISHING',
                    lease_expires_at = DATE_SUB(NOW(), INTERVAL 1 SECOND)
                WHERE id = %d AND job_id = %d
                """.formatted(publishing.claim().attemptId(), jobId));
        }
        assertThat(firstRecovery.recoverExpiredAttempts(1)).isZero();
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(job.status, ':', attempt.status)
                FROM visualization_bim_lw_jobs job
                JOIN visualization_bim_lw_attempts attempt
                  ON attempt.job_id = job.id
                WHERE job.id = %d AND attempt.id = %d
                """.formatted(jobId, publishing.claim().attemptId())))
                .isEqualTo("RUNNING:PUBLISHING");
        }

        CanonicalFixture stale;
        try (Connection connection = connection(url)) {
            stale = insertCanonicalFixture(connection, "claim-stale");
            publishModelRevision(connection, stale);
        }
        long staleJobId = jobRepository.createOrFindJob(
            jobCommand(stale, "claim-stale-job")
        );
        try (Connection connection = connection(url)) {
            admitJob(connection, staleJobId, stale, "claim-stale-rollout");
            execute(connection, """
                UPDATE data_model_integrations
                SET published_revision_id = NULL
                WHERE id = %d
                """.formatted(stale.modelId()));
        }

        assertThat(firstWorker.claimPending(claimRequest("claim-worker-a")))
            .isEmpty();
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(staleJobId))).isEqualTo("PENDING");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE job_id = %d
                """.formatted(staleJobId))).isZero();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_DASHBOARD_URL", matches = ".+")
    void v102CreatesOneAdmittedJobAndReadsItFromTheProjectDashboard()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_DASHBOARD_URL");
        migrate(url, "102");

        CanonicalFixture fixture;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "dashboard-admission");
            execute(connection, """
                UPDATE data_file_resources
                SET process_status = 'PROCESSED'
                WHERE id = %d AND project_id = %d
                """.formatted(fixture.fileId(), fixture.projectId()));
            publishModelRevision(connection, fixture);
        }
        DriverManagerDataSource source = dataSource(url);
        var jdbc = new NamedParameterJdbcTemplate(source);
        BimLwV2PublicationRepository publication = new BimLwV2PublicationRepository(
            jdbc,
            new DataSourceTransactionManager(source)
        );
        var normalizer = new JdbcBimLwV2IfcOnDemandNormalizationRepository(jdbc);
        var normalizationCommand = new BimLwV2IfcOnDemandNormalizationRepository.Command(
            fixture.projectId(), fixture.modelId(), fixture.fileId(),
            fixture.revisionId(), fixture.revisionObjectId(),
            fixture.sourceObjectVersionId(), fixture.sourceChecksum(),
            fixture.sourceSize()
        );
        Runnable sourcePreparation = () -> normalizer.normalize(normalizationCommand);
        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE data_file_resources SET mime_type='application/octet-stream'
                WHERE id=%d
                """.formatted(fixture.fileId()));
            execute(connection, """
                UPDATE data_file_revisions SET mime_type='application/octet-stream'
                WHERE id=%d
                """.formatted(fixture.revisionId()));
            execute(connection, """
                UPDATE data_file_object_versions SET content_type='application/octet-stream'
                WHERE id=%d
                """.formatted(fixture.sourceObjectVersionId()));
            execute(connection, """
                UPDATE data_storage_objects SET content_type='application/octet-stream'
                WHERE id=%d
                """.formatted(fixture.sourceStorageObjectId()));
        }
        CreateJobCommand command = jobCommand(
            fixture,
            "dashboard-admission-job",
            PACKAGE_SCHEMA_VERSION,
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            DESIRED_CONFIG_HASH,
            "application/ifc"
        );

        assertThat(publication.createOrFindAdmittedJob(
            command, sourcePreparation, "isolated-main-agent", "dashboard admission gate"
        )).isEmpty();
        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_jobs
                WHERE file_id = %d AND revision_id = %d
                """.formatted(fixture.fileId(), fixture.revisionId()))).isZero();
            assertThat(queryString(connection, """
                SELECT CONCAT_WS('|', file.mime_type, revision.mime_type,
                    version.content_type, object.content_type)
                FROM data_file_resources file
                JOIN data_file_revisions revision ON revision.id=file.current_revision_id
                JOIN data_file_object_versions version ON version.id=%d
                JOIN data_storage_objects object ON object.id=version.storage_object_id
                WHERE file.id=%d
                """.formatted(fixture.sourceObjectVersionId(), fixture.fileId())))
                .isEqualTo("application/octet-stream|application/octet-stream|"
                    + "application/octet-stream|application/octet-stream");
            approveProjectRollout(
                connection, fixture.projectId(), "dashboard-admission-rollout"
            );
        }

        CountDownLatch ready = new CountDownLatch(10);
        CountDownLatch go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(10)) {
            List<Future<OptionalLong>> submissions = new java.util.ArrayList<>();
            for (int index = 0; index < 10; index++) {
                submissions.add(executor.submit(() -> {
                    ready.countDown();
                    assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                    return publication.createOrFindAdmittedJob(
                        command,
                        sourcePreparation,
                        "isolated-main-agent",
                        "dashboard admission gate"
                    );
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            Set<Long> jobIds = new java.util.HashSet<>();
            for (Future<OptionalLong> submission : submissions) {
                OptionalLong result = submission.get(20, TimeUnit.SECONDS);
                assertThat(result).isPresent();
                jobIds.add(result.getAsLong());
            }
            assertThat(jobIds).hasSize(1);
        }

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_jobs
                WHERE file_id = %d AND revision_id = %d AND status = 'PENDING'
                """.formatted(fixture.fileId(), fixture.revisionId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_rollout_admissions admission
                JOIN visualization_bim_lw_jobs job ON job.id = admission.job_id
                WHERE job.file_id = %d AND job.revision_id = %d
                  AND admission.status = 'APPROVED'
                """.formatted(fixture.fileId(), fixture.revisionId()))).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_rollout_decisions decision
                JOIN visualization_bim_lw_rollout_admissions admission
                  ON admission.id = decision.admission_id
                JOIN visualization_bim_lw_jobs job ON job.id = admission.job_id
                WHERE job.file_id = %d AND job.revision_id = %d
                  AND decision.decision_type = 'ADMISSION_APPROVED'
                """.formatted(fixture.fileId(), fixture.revisionId()))).isEqualTo(1);
            assertThat(queryString(connection, """
                SELECT CONCAT_WS('|', job.source_mime_type, file.mime_type,
                    revision.mime_type, version.content_type, object.content_type)
                FROM visualization_bim_lw_jobs job
                JOIN data_file_resources file ON file.id=job.file_id
                JOIN data_file_revisions revision ON revision.id=job.revision_id
                JOIN data_file_object_versions version
                  ON version.id=job.source_object_version_id
                JOIN data_storage_objects object ON object.id=version.storage_object_id
                WHERE job.file_id=%d AND job.revision_id=%d
                """.formatted(fixture.fileId(), fixture.revisionId())))
                .isEqualTo("application/ifc|application/ifc|application/ifc|"
                    + "application/ifc|application/ifc");
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                WHERE job.file_id = %d AND job.revision_id = %d
                """.formatted(fixture.fileId(), fixture.revisionId()))).isZero();
        }

        BimLwV2SubmissionProperties submission = new BimLwV2SubmissionProperties();
        submission.setEnabled(true);
        DataHubBimLwV2ProjectDashboardReader dashboard =
            new DataHubBimLwV2ProjectDashboardReader(
                new NamedParameterJdbcTemplate(dataSource(url)),
                new UnifiedFileOpaqueCodec(),
                submission
            );
        var result = dashboard.read(
            fixture.projectId(), null, 50, Set.of(ModelPreviewAction.values())
        );
        assertThat(result.items())
            .filteredOn(item -> item.fileName().equals("dashboard-admission.ifc"))
            .singleElement()
            .satisfies(item -> {
                assertThat(item.state()).isEqualTo(ProjectBimLwItemState.QUEUED);
                assertThat(item.fileId()).startsWith("lfh_");
                assertThat(item.modelId()).startsWith("bmm_");
                assertThat(item.revisionId()).startsWith("bmr_");
                assertThat(item.jobId()).startsWith("bmj_");
                assertThat(item.allowedActions()).isEmpty();
                assertThat(item.progressBasisPoints()).isNull();
            });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_CLAIM_URL", matches = ".+")
    void v83PauseAndResumeInvalidatesAPreviouslySelectedAdmissionFence()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_CLAIM_URL");
        migrate(url, "83");
        migrate(url, "84");
        CanonicalFixture fixture;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "claim-stale-fence");
            publishModelRevision(connection, fixture);
        }
        BimLwV2PublicationRepository jobRepository = repository(url);
        long jobId = jobRepository.createOrFindJob(
            jobCommand(fixture, "claim-stale-fence-job")
        );
        RolloutFixture rollout;
        try (Connection connection = connection(url)) {
            rollout = admitJob(
                connection,
                jobId,
                fixture,
                "claim-stale-fence-rollout"
            );
        }

        DriverManagerDataSource dataSource = dataSource(url);
        var worker = claimRepository(
            dataSource,
            new AdmissionFenceInvalidatingJdbcTemplate(
                dataSource,
                url,
                rollout
            )
        );

        assertThat(worker.claimPending(claimRequest("claim-stale-fence-worker")))
            .isEmpty();
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(status, ':', row_version)
                FROM visualization_bim_lw_rollout_admissions
                WHERE id = %d
                """.formatted(rollout.admissionId())))
                .isEqualTo("APPROVED:2");
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(jobId))).isEqualTo("PENDING");
            assertThat(queryInt(connection, """
                SELECT COUNT(*) FROM visualization_bim_lw_attempts
                WHERE job_id = %d
                """.formatted(jobId))).isZero();
            pauseAdmission(
                connection,
                rollout,
                "claim-stale-fence-final",
                2L
            );
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_RETRY_URL", matches = ".+")
    void v83RequeuesOneDueRetryAcrossTwoCoordinatorsAndHonorsRolloutPause()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_RETRY_URL");
        migrate(url, "83");
        migrate(url, "84");

        CanonicalFixture admitted;
        try (Connection connection = connection(url)) {
            admitted = insertCanonicalFixture(connection, "retry-admitted");
            publishModelRevision(connection, admitted);
        }
        BimLwV2PublicationRepository jobRepository = repository(url);
        long admittedJobId = jobRepository.createOrFindJob(
            jobCommand(admitted, "retry-admitted-job")
        );
        try (Connection connection = connection(url)) {
            admitJob(connection, admittedJobId, admitted, "retry-admitted-rollout");
        }
        var admittedAttempt = jobRepository.startAttempt(
            attemptCommand(admittedJobId, "retry-admitted-attempt")
        );
        makeRetryDue(url, admittedJobId, admittedAttempt.attemptId());

        CountDownLatch candidatesSelected = new CountDownLatch(2);
        DriverManagerDataSource firstDataSource = dataSource(url);
        DriverManagerDataSource secondDataSource = dataSource(url);
        BimLwV2RetryRepository firstCoordinator = retryRepository(
            firstDataSource,
            new RetryCandidateCoordinatedJdbcTemplate(
                firstDataSource,
                candidatesSelected
            )
        );
        BimLwV2RetryRepository secondCoordinator = retryRepository(
            secondDataSource,
            new RetryCandidateCoordinatedJdbcTemplate(
                secondDataSource,
                candidatesSelected
            )
        );
        RetryRequest retryRequest = retryRequest();
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<RetryResult> first = executor.submit(() ->
                firstCoordinator.requeueDue(retryRequest)
            );
            Future<RetryResult> second = executor.submit(() ->
                secondCoordinator.requeueDue(retryRequest)
            );
            RetryResult firstResult = first.get(15, TimeUnit.SECONDS);
            RetryResult secondResult = second.get(15, TimeUnit.SECONDS);
            assertThat(firstResult.examined() + secondResult.examined())
                .isEqualTo(2);
            assertThat(firstResult.requeued() + secondResult.requeued())
                .isEqualTo(1);
        }
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(admittedJobId))).isEqualTo("PENDING");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE job_id = %d
                """.formatted(admittedJobId))).isEqualTo(1);
        }

        CanonicalFixture paused;
        try (Connection connection = connection(url)) {
            paused = insertCanonicalFixture(connection, "retry-paused");
            publishModelRevision(connection, paused);
        }
        long pausedJobId = jobRepository.createOrFindJob(
            jobCommand(paused, "retry-paused-job")
        );
        RolloutFixture pausedRollout;
        try (Connection connection = connection(url)) {
            pausedRollout = admitJob(
                connection,
                pausedJobId,
                paused,
                "retry-paused-rollout"
            );
        }
        var pausedAttempt = jobRepository.startAttempt(
            attemptCommand(pausedJobId, "retry-paused-attempt")
        );
        makeRetryDue(url, pausedJobId, pausedAttempt.attemptId());
        try (Connection connection = connection(url)) {
            pauseAdmission(connection, pausedRollout, "retry-paused");
        }

        DriverManagerDataSource pausedDataSource = dataSource(url);
        var pausedResult = retryRepository(
            pausedDataSource,
            new NamedParameterJdbcTemplate(pausedDataSource)
        ).requeueDue(retryRequest);
        assertThat(pausedResult.examined()).isEqualTo(1);
        assertThat(pausedResult.requeued()).isZero();
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT status FROM visualization_bim_lw_jobs WHERE id = %d
                """.formatted(pausedJobId))).isEqualTo("RETRYABLE_FAILED");
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V2_RETRY_URL", matches = ".+")
    void v84CanonicalFenceBlocksPhysicalVersionReplacementAndLaterClaimRejectsDrift()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_RETRY_URL");
        migrate(url, "83");
        migrate(url, "84");

        CanonicalFixture fixture;
        try (Connection connection = connection(url)) {
            fixture = insertCanonicalFixture(connection, "retry-physical-fence");
            publishModelRevision(connection, fixture);
        }
        BimLwV2PublicationRepository jobRepository = repository(url);
        long jobId = jobRepository.createOrFindJob(
            jobCommand(fixture, "retry-physical-fence-job")
        );
        try (Connection connection = connection(url)) {
            admitJob(
                connection,
                jobId,
                fixture,
                "retry-physical-fence-rollout"
            );
        }
        var attempt = jobRepository.startAttempt(
            attemptCommand(jobId, "retry-physical-fence-attempt")
        );
        makeRetryDue(url, jobId, attempt.attemptId());

        DriverManagerDataSource retryDataSource = dataSource(url);
        var coordinatedTemplate = new ExactSourceFenceCoordinatedJdbcTemplate(
            retryDataSource,
            "bim-lw-retry-physical-fence"
        );
        BimLwV2RetryRepository retry = retryRepository(
            retryDataSource,
            coordinatedTemplate
        );
        String replacementPhysicalVersion = digest(
            "retry-physical-fence-replacement"
        );
        CountDownLatch replacementStarted = new CountDownLatch(1);

        try (
            var retryExecutor = Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "bim-lw-retry-physical-fence")
            );
            var updateExecutor = Executors.newSingleThreadExecutor()
        ) {
            Future<RetryResult> retryFuture = retryExecutor.submit(() ->
                retry.requeueDue(retryRequest())
            );
            assertThat(
                coordinatedTemplate.awaitExactSourceFence(10, TimeUnit.SECONDS)
            ).as("retry must hold the exact physical source fence").isTrue();

            Future<Integer> replacement = updateExecutor.submit(() -> {
                try (Connection connection = connection(url)) {
                    execute(connection, "SET SESSION innodb_lock_wait_timeout = 10");
                    replacementStarted.countDown();
                    return executeUpdate(connection, """
                        UPDATE data_storage_objects
                        SET object_version = '%s'
                        WHERE id = %d
                        """.formatted(
                            replacementPhysicalVersion,
                            fixture.sourceStorageObjectId()
                        ));
                }
            });
            assertThat(replacementStarted.await(10, TimeUnit.SECONDS))
                .as("physical source replacement must reach the database call")
                .isTrue();
            Thread.sleep(300);
            assertThat(replacement.isDone())
                .as("physical source replacement must wait for the retry fence")
                .isFalse();

            coordinatedTemplate.releaseExactSourceFence();
            RetryResult retried = retryFuture.get(15, TimeUnit.SECONDS);
            assertThat(retried.examined()).isEqualTo(1);
            assertThat(retried.requeued()).isEqualTo(1);
            assertThat(replacement.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            coordinatedTemplate.releaseExactSourceFence();
        }

        DriverManagerDataSource claimDataSource = dataSource(url);
        BimLwV2AttemptClaimRepository claimAfterDrift = claimRepository(
            claimDataSource,
            new NamedParameterJdbcTemplate(claimDataSource)
        );
        assertThat(claimAfterDrift.claimPending(
            claimRequest("claim-after-physical-drift")
        )).isEmpty();
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT object_version
                FROM data_storage_objects
                WHERE id = %d
                """.formatted(fixture.sourceStorageObjectId())))
                .isEqualTo(replacementPhysicalVersion);
            assertThat(queryString(connection, """
                SELECT source_physical_object_version_id
                FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(jobId)))
                .isEqualTo(fixture.sourcePhysicalObjectVersionId());
            assertThat(queryString(connection, """
                SELECT status
                FROM visualization_bim_lw_jobs
                WHERE id = %d
                """.formatted(jobId))).isEqualTo("PENDING");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE job_id = %d
                """.formatted(jobId))).isEqualTo(1);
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
        var dataSource = dataSource(url);
        return new BimLwV2PublicationRepository(
            new NamedParameterJdbcTemplate(dataSource),
            new DataSourceTransactionManager(dataSource)
        );
    }

    private static BimLwV2AttemptClaimRepository claimRepository(
        DriverManagerDataSource dataSource,
        NamedParameterJdbcTemplate jdbcTemplate
    ) {
        var admission = new BimLwV2RolloutAdmissionRepository(jdbcTemplate);
        return new BimLwV2AttemptClaimRepository(
            jdbcTemplate,
            new BimLwV2PublicationRepository(
                jdbcTemplate,
                new DataSourceTransactionManager(dataSource),
                admission
            )
        );
    }

    private static BimLwV2AttemptLifecycleRepository lifecycleRepository(
        String url
    ) {
        var dataSource = dataSource(url);
        return new BimLwV2AttemptLifecycleRepository(
            new NamedParameterJdbcTemplate(dataSource),
            new DataSourceTransactionManager(dataSource)
        );
    }

    private static BimLwV2RetryRepository retryRepository(
        DriverManagerDataSource dataSource,
        NamedParameterJdbcTemplate jdbcTemplate
    ) {
        return new BimLwV2RetryRepository(
            jdbcTemplate,
            new DataSourceTransactionManager(dataSource),
            new BimLwV2RolloutAdmissionRepository(jdbcTemplate)
        );
    }

    private static RetryRequest retryRequest() {
        return new RetryRequest(
            8,
            3,
            Duration.ofMinutes(1),
            Duration.ofHours(1)
        );
    }

    private static void makeRetryDue(
        String url,
        long jobId,
        long attemptId
    ) throws SQLException {
        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE visualization_bim_lw_attempts
                SET status = 'RETRYABLE_FAILED',
                    lease_owner = NULL,
                    lease_expires_at = NULL,
                    finished_at = DATE_SUB(NOW(), INTERVAL 5 MINUTE),
                    failure_code = 'RETRY_TEST',
                    failure_message = 'BIM-LW retry integration fixture'
                WHERE id = %d AND job_id = %d
                """.formatted(attemptId, jobId));
            execute(connection, """
                UPDATE visualization_bim_lw_jobs
                SET status = 'RETRYABLE_FAILED', row_version = row_version + 1
                WHERE id = %d AND status = 'RUNNING'
                """.formatted(jobId));
        }
    }

    private static RolloutFixture approveProjectRollout(
        Connection connection,
        long projectId,
        String seed
    ) throws SQLException {
        long cohortVersion = queryLong(connection, """
            SELECT COALESCE(MAX(cohort_version), 0) + 1
            FROM visualization_bim_lw_rollout_cohorts
            """);
        execute(connection, """
            INSERT INTO visualization_bim_lw_rollout_cohorts (
                cohort_key, stage, cohort_version, status,
                approved_by, approval_reason
            ) VALUES (
                '%s', 'PILOT_2', %d, 'APPROVED',
                'isolated-main-agent', 'isolated dashboard admission test'
            )
            """.formatted(digest(seed + "-cohort"), cohortVersion));
        long cohortId = queryLong(connection, "SELECT LAST_INSERT_ID()");
        execute(connection, """
            INSERT INTO visualization_bim_lw_rollout_cohort_projects (
                cohort_id, cohort_version, project_id, status,
                approved_by, approval_reason
            ) VALUES (
                %d, %d, %d, 'ALLOWED',
                'isolated-main-agent', 'isolated dashboard allowlist test'
            )
            """.formatted(cohortId, cohortVersion, projectId));
        insertRolloutDecision(
            connection,
            seed + "-cohort-approved",
            cohortId,
            null,
            null,
            "COHORT",
            "COHORT_APPROVED",
            null,
            "APPROVED",
            null,
            0L
        );
        insertRolloutDecision(
            connection,
            seed + "-project-allowed",
            cohortId,
            null,
            projectId,
            "PROJECT",
            "PROJECT_ALLOWED",
            null,
            "ALLOWED",
            null,
            0L
        );
        return new RolloutFixture(cohortId, cohortVersion, projectId, 0L);
    }

    private static RolloutFixture admitJob(
        Connection connection,
        long jobId,
        CanonicalFixture fixture,
        String seed
    ) throws SQLException {
        long cohortVersion = jobId;
        execute(connection, """
            INSERT INTO visualization_bim_lw_rollout_cohorts (
                cohort_key, stage, cohort_version, status,
                approved_by, approval_reason
            ) VALUES (
                '%s', 'PILOT_2', %d, 'APPROVED',
                'isolated-main-agent', 'isolated rollout admission test'
            )
            """.formatted(digest(seed + "-cohort"), cohortVersion));
        long cohortId = queryLong(connection, "SELECT LAST_INSERT_ID()");
        execute(connection, """
            INSERT INTO visualization_bim_lw_rollout_cohort_projects (
                cohort_id, cohort_version, project_id, status,
                approved_by, approval_reason
            ) VALUES (
                %d, %d, %d, 'ALLOWED',
                'isolated-main-agent', 'isolated project allowlist test'
            )
            """.formatted(cohortId, cohortVersion, fixture.projectId()));
        execute(connection, """
            INSERT INTO visualization_bim_lw_rollout_admissions (
                admission_key, cohort_id, cohort_version, job_id,
                project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version,
                desired_config_hash, target_generation, status,
                approved_by, approval_reason
            )
            SELECT
                '%s', %d, %d, job.id,
                job.project_id, job.model_id, job.file_id, job.revision_id,
                job.source_revision_object_id, job.source_object_version_id,
                job.desired_profile, job.package_schema_version,
                job.desired_worker_build_id, job.desired_converter_version,
                job.desired_config_hash, job.target_generation, 'APPROVED',
                'isolated-main-agent', 'isolated exact target admission test'
            FROM visualization_bim_lw_jobs job
            WHERE job.id = %d
            """.formatted(
                digest(seed + "-admission"),
                cohortId,
                cohortVersion,
                jobId
            ));
        long admissionId = queryLong(connection, "SELECT LAST_INSERT_ID()");
        insertRolloutDecision(
            connection,
            seed + "-cohort-approved",
            cohortId,
            null,
            null,
            "COHORT",
            "COHORT_APPROVED",
            null,
            "APPROVED",
            null,
            0L
        );
        insertRolloutDecision(
            connection,
            seed + "-project-allowed",
            cohortId,
            null,
            fixture.projectId(),
            "PROJECT",
            "PROJECT_ALLOWED",
            null,
            "ALLOWED",
            null,
            0L
        );
        insertRolloutDecision(
            connection,
            seed + "-admission-approved",
            cohortId,
            admissionId,
            fixture.projectId(),
            "ADMISSION",
            "ADMISSION_APPROVED",
            null,
            "APPROVED",
            null,
            0L
        );
        return new RolloutFixture(
            cohortId,
            cohortVersion,
            fixture.projectId(),
            admissionId
        );
    }

    private static void pauseAdmission(
        Connection connection,
        RolloutFixture rollout,
        String seed
    ) throws SQLException {
        pauseAdmission(connection, rollout, seed, 0L);
    }

    private static void pauseAdmission(
        Connection connection,
        RolloutFixture rollout,
        String seed,
        long expectedRowVersion
    ) throws SQLException {
        assertThat(executeUpdate(connection, """
            UPDATE visualization_bim_lw_rollout_admissions
            SET status = 'PAUSED', row_version = row_version + 1
            WHERE id = %d AND status = 'APPROVED' AND row_version = %d
            """.formatted(
                rollout.admissionId(),
                expectedRowVersion
            ))).isEqualTo(1);
        insertRolloutDecision(
            connection,
            seed + "-admission-paused",
            rollout.cohortId(),
            rollout.admissionId(),
            rollout.projectId(),
            "ADMISSION",
            "ADMISSION_PAUSED",
            "APPROVED",
            "PAUSED",
            expectedRowVersion,
            expectedRowVersion + 1L
        );
    }

    private static void resumeAdmission(
        Connection connection,
        RolloutFixture rollout,
        String seed
    ) throws SQLException {
        assertThat(executeUpdate(connection, """
            UPDATE visualization_bim_lw_rollout_admissions
            SET status = 'APPROVED', row_version = row_version + 1
            WHERE id = %d AND status = 'PAUSED' AND row_version = 1
            """.formatted(rollout.admissionId()))).isEqualTo(1);
        insertRolloutDecision(
            connection,
            seed + "-admission-resumed",
            rollout.cohortId(),
            rollout.admissionId(),
            rollout.projectId(),
            "ADMISSION",
            "ADMISSION_RESUMED",
            "PAUSED",
            "APPROVED",
            1L,
            2L
        );
    }

    private static void insertRolloutDecision(
        Connection connection,
        String seed,
        long cohortId,
        Long admissionId,
        Long projectId,
        String scopeType,
        String decisionType,
        String previousStatus,
        String resultingStatus,
        Long expectedRowVersion,
        long resultingRowVersion
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_rollout_decisions (
                event_id, idempotency_key, cohort_id, admission_id,
                project_id, scope_type, decision_type, previous_status,
                resulting_status, expected_row_version,
                resulting_row_version, actor_principal, reason
            ) VALUES (
                '%s', '%s', %d, %s, %s, '%s', '%s', %s,
                '%s', %s, %d, 'isolated-main-agent',
                'isolated rollout decision test'
            )
            """.formatted(
                UUID.randomUUID().toString(),
                digest(seed),
                cohortId,
                sqlNullableLong(admissionId),
                sqlNullableLong(projectId),
                scopeType,
                decisionType,
                sqlNullableText(previousStatus),
                resultingStatus,
                sqlNullableLong(expectedRowVersion),
                resultingRowVersion
            ));
    }

    private static String sqlNullableLong(Long value) {
        return value == null ? "NULL" : value.toString();
    }

    private static String sqlNullableText(String value) {
        return value == null ? "NULL" : "'" + value + "'";
    }

    private static BimLwV2AttemptClaimPort.ClaimRequest claimRequest(
        String ownerPrefix
    ) {
        return new BimLwV2AttemptClaimPort.ClaimRequest(
            1,
            "IFC_OPEN_SOURCE",
            DESIRED_WORKER_BUILD_ID,
            DESIRED_CONVERTER_VERSION,
            "ifc-open-source-test",
            DESIRED_CONFIG_HASH,
            ownerPrefix,
            300
        );
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(
            url,
            requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
            requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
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
        return jobCommand(
            fixture,
            seed,
            packageSchemaVersion,
            desiredWorkerBuildId,
            desiredConverterVersion,
            desiredConfigHash,
            "application/x-step"
        );
    }

    private static CreateJobCommand jobCommand(
        CanonicalFixture fixture,
        String seed,
        String packageSchemaVersion,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash,
        String sourceMimeType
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
            sourceMimeType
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

    private static long insertV68Job(
        Connection connection,
        CanonicalFixture fixture,
        String seed,
        String workerBuildId,
        String converterVersion,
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
                'BIM_VIEW', '%s', '%s', '%s', '%s',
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
                PACKAGE_SCHEMA_VERSION,
                workerBuildId,
                converterVersion,
                configHash,
                fixture.sourceChecksum(),
                fixture.sourceSize()
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertV69Job(
        Connection connection,
        CanonicalFixture fixture,
        String seed,
        String workerBuildId,
        String converterVersion,
        String configHash
    ) throws SQLException {
        execute(connection, """
            INSERT INTO visualization_bim_lw_jobs (
                job_key, project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version,
                desired_config_hash, target_generation,
                source_checksum, source_size_bytes, source_mime_type
            ) VALUES (
                '%s', %d, %d, %d, %d, %d, %d,
                'BIM_VIEW', '%s', '%s', '%s', '%s', 1,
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
                PACKAGE_SCHEMA_VERSION,
                workerBuildId,
                converterVersion,
                configHash,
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
        return insertV68Attempt(
            connection, jobId, attemptNo, status, seed, active, DESIRED_CONFIG_HASH
        );
    }

    private static long insertV68Attempt(
        Connection connection,
        long jobId,
        int attemptNo,
        String status,
        String seed,
        boolean active,
        String configHash
    ) throws SQLException {
        String leaseOwner = active ? "'v68-upgrade-worker'" : "NULL";
        String leaseExpiresAt = active ? "DATE_ADD(NOW(), INTERVAL 5 MINUTE)" : "NULL";
        String finishedAt = active ? "NULL" : "NOW()";
        execute(connection, """
            INSERT INTO visualization_bim_lw_attempts (
                job_id, attempt_no, provider_id, worker_build_id,
                converter_version, provider_version, config_digest,
                status, lease_epoch, fencing_token,
                lease_owner, lease_expires_at, started_at, finished_at
            ) VALUES (
                %d, %d, 'OPEN_IFC', '%s', '%s', 'provider-v68', '%s',
                '%s', 1, '%s', %s, %s, NOW(), %s
            )
            """.formatted(
                jobId,
                attemptNo,
                DESIRED_WORKER_BUILD_ID,
                DESIRED_CONVERTER_VERSION,
                configHash,
                status,
                digest(seed + "-fence"),
                leaseOwner,
                leaseExpiresAt,
                finishedAt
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
        markStorageObjectCompleted(connection, manifestObjectId);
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
        String sourcePhysicalObjectVersionId = digest(seed + "-physical-source");
        prepareExactSourceStorageEvidence(
            connection,
            sourceStorageObjectId,
            sourcePhysicalObjectVersionId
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
            sourceStorageObjectId,
            sourcePhysicalObjectVersionId,
            sourceChecksum,
            sourceSize
        );
    }

    private static void prepareExactSourceStorageEvidence(
        Connection connection,
        long storageObjectId,
        String physicalObjectVersionId
    ) throws SQLException {
        execute(connection, """
            UPDATE data_storage_objects
            SET object_version = '%s',
                content_type = 'application/x-step',
                migration_status = 'COMPLETED'
            WHERE id = %d
            """.formatted(physicalObjectVersionId, storageObjectId));
    }

    private static void publishModelRevision(
        Connection connection,
        CanonicalFixture fixture
    ) throws SQLException {
        execute(connection, """
            UPDATE data_model_integrations
            SET status = 'PUBLISHED',
                published_revision_id = %d
            WHERE project_id = %d AND id = %d
            """.formatted(
                fixture.revisionId(),
                fixture.projectId(),
                fixture.modelId()
            ));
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
        markStorageObjectCompleted(connection, manifestObjectId);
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
            markStorageObjectCompleted(connection, objectId);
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
        prepareV70PublicationEvidenceIfAvailable(
            connection,
            jobId,
            attemptId,
            artifactSetId,
            seed
        );
        return artifactSetId;
    }

    private static void prepareV70PublicationEvidenceIfAvailable(
        Connection connection,
        long jobId,
        long attemptId,
        long artifactSetId,
        String seed
    ) throws SQLException {
        if (queryInt(connection, """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name = 'visualization_bim_lw_attempt_artifact_batches'
            """) != 1) {
            return;
        }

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
        prepareV70StorageEvidence(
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
                prepareV70StorageEvidence(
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

    private static void prepareV70StorageEvidence(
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

    private static String visualPointerSql(
        long artifactSetId,
        CanonicalFixture fixture
    ) {
        return """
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
                %d, 'object://asset/%s', '%s', 'READY'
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

    private static long insertPublicationStorageObject(
        Connection connection,
        String seed,
        String batchDigest
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, object_version,
                checksum, content_type, size_bytes,
                source_provider, source_uri_digest, source_path_digest,
                storage_state, migration_status, last_verified_at
            ) VALUES (
                'MINIO', 'isolated-bim-lw', '%s/%s', 'version-1',
                '%s', 'application/octet-stream', 1,
                'BIM_LW_ARTIFACT', '%s', '%s',
                'OBJECT_STORED', 'STAGED', NOW()
            )
            """.formatted(
                seed,
                UUID.randomUUID(),
                digest(seed + "-checksum"),
                batchDigest,
                digest(seed + "-path")
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static String explainKey(Connection connection, String batchDigest)
        throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery("""
                EXPLAIN SELECT id
                FROM data_storage_objects
                WHERE source_uri_digest = '%s'
                ORDER BY id
                FOR UPDATE
                """.formatted(batchDigest))
        ) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString("key");
        }
    }

    private static int lockPublicationBatch(Connection connection, String batchDigest)
        throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery("""
                SELECT id
                FROM data_storage_objects
                WHERE source_uri_digest = '%s'
                ORDER BY id
                FOR UPDATE
                """.formatted(batchDigest))
        ) {
            int rows = 0;
            while (resultSet.next()) rows++;
            return rows;
        }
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

    private static int executeUpdate(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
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

    private static final class CanonicalLockCoordinatedJdbcTemplate
        extends NamedParameterJdbcTemplate {

        private final String coordinatedThreadName;
        private final CountDownLatch canonicalLocked = new CountDownLatch(1);
        private final CountDownLatch releaseCanonical = new CountDownLatch(1);

        private CanonicalLockCoordinatedJdbcTemplate(
            DriverManagerDataSource dataSource,
            String coordinatedThreadName
        ) {
            super(dataSource);
            this.coordinatedThreadName = coordinatedThreadName;
        }

        @Override
        public <T> List<T> queryForList(
            String sql,
            Map<String, ?> parameterMap,
            Class<T> elementType
        ) {
            List<T> rows = super.queryForList(sql, parameterMap, elementType);
            coordinateCanonicalLock(sql);
            return rows;
        }

        @Override
        public <T> T queryForObject(
            String sql,
            Map<String, ?> parameterMap,
            RowMapper<T> rowMapper
        ) {
            T row = super.queryForObject(sql, parameterMap, rowMapper);
            coordinateCanonicalLock(sql);
            return row;
        }

        private void coordinateCanonicalLock(String sql) {
            if (!Thread.currentThread().getName().equals(coordinatedThreadName)
                || !sql.contains("data_file_revision_objects")
                || !sql.contains("FOR UPDATE")) {
                return;
            }
            canonicalLocked.countDown();
            try {
                if (!releaseCanonical.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException(
                        "Timed out waiting to release the canonical BIM-LW test lock"
                    );
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(
                    "Interrupted while holding the canonical BIM-LW test lock",
                    exception
                );
            }
        }

        private boolean awaitCanonicalLock(long timeout, TimeUnit unit)
            throws InterruptedException {
            return canonicalLocked.await(timeout, unit);
        }

        private void releaseCanonicalLock() {
            releaseCanonical.countDown();
        }
    }

    private static final class ExactSourceFenceCoordinatedJdbcTemplate
        extends NamedParameterJdbcTemplate {

        private final String coordinatedThreadName;
        private final CountDownLatch exactSourceFenced = new CountDownLatch(1);
        private final CountDownLatch releaseExactSource = new CountDownLatch(1);

        private ExactSourceFenceCoordinatedJdbcTemplate(
            DriverManagerDataSource dataSource,
            String coordinatedThreadName
        ) {
            super(dataSource);
            this.coordinatedThreadName = coordinatedThreadName;
        }

        @Override
        public <T> T queryForObject(
            String sql,
            Map<String, ?> parameterMap,
            RowMapper<T> rowMapper
        ) {
            T row = super.queryForObject(sql, parameterMap, rowMapper);
            if (Thread.currentThread().getName().equals(coordinatedThreadName)
                && sql.contains("FROM core_projects project")
                && sql.contains("JOIN data_storage_objects source_object")
                && sql.contains("FOR UPDATE")) {
                exactSourceFenced.countDown();
                try {
                    if (!releaseExactSource.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                            "Timed out waiting to release the exact-source fence"
                        );
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                        "Interrupted while holding the exact-source fence",
                        exception
                    );
                }
            }
            return row;
        }

        private boolean awaitExactSourceFence(long timeout, TimeUnit unit)
            throws InterruptedException {
            return exactSourceFenced.await(timeout, unit);
        }

        private void releaseExactSourceFence() {
            releaseExactSource.countDown();
        }
    }

    private static final class ClaimSelectionObservedJdbcTemplate
        extends NamedParameterJdbcTemplate {

        private final CountDownLatch pendingSelected = new CountDownLatch(1);

        private ClaimSelectionObservedJdbcTemplate(
            DriverManagerDataSource dataSource
        ) {
            super(dataSource);
        }

        @Override
        public <T> List<T> queryForList(
            String sql,
            SqlParameterSource parameterSource,
            Class<T> elementType
        ) {
            List<T> rows = super.queryForList(sql, parameterSource, elementType);
            if (
                sql.contains("FROM visualization_bim_lw_jobs job")
                && sql.contains("job.status = 'PENDING'")
                && !rows.isEmpty()
            ) {
                pendingSelected.countDown();
            }
            return rows;
        }

        private boolean awaitPendingSelection(long timeout, TimeUnit unit)
            throws InterruptedException {
            return pendingSelected.await(timeout, unit);
        }

        @Override
        public <T> List<T> query(
            String sql,
            SqlParameterSource parameterSource,
            RowMapper<T> rowMapper
        ) {
            List<T> rows = super.query(sql, parameterSource, rowMapper);
            if (
                sql.contains("FROM visualization_bim_lw_jobs job")
                && sql.contains("job.status = 'PENDING'")
                && !rows.isEmpty()
            ) {
                pendingSelected.countDown();
            }
            return rows;
        }
    }

    private static final class AdmissionFenceInvalidatingJdbcTemplate
        extends NamedParameterJdbcTemplate {

        private final String url;
        private final RolloutFixture rollout;
        private boolean invalidated;

        private AdmissionFenceInvalidatingJdbcTemplate(
            DriverManagerDataSource dataSource,
            String url,
            RolloutFixture rollout
        ) {
            super(dataSource);
            this.url = url;
            this.rollout = rollout;
        }

        @Override
        public <T> List<T> query(
            String sql,
            SqlParameterSource parameterSource,
            RowMapper<T> rowMapper
        ) {
            List<T> rows = super.query(sql, parameterSource, rowMapper);
            if (
                !invalidated
                && sql.contains("FROM visualization_bim_lw_jobs job")
                && sql.contains("job.status = 'PENDING'")
                && !rows.isEmpty()
            ) {
                invalidated = true;
                try (Connection connection = connection(url)) {
                    pauseAdmission(connection, rollout, "claim-race");
                    resumeAdmission(connection, rollout, "claim-race");
                } catch (SQLException exception) {
                    throw new IllegalStateException(
                        "Unable to invalidate the isolated rollout fence",
                        exception
                    );
                }
            }
            return rows;
        }
    }

    private static final class RetryCandidateCoordinatedJdbcTemplate
        extends NamedParameterJdbcTemplate {

        private final CountDownLatch candidatesSelected;

        private RetryCandidateCoordinatedJdbcTemplate(
            DriverManagerDataSource dataSource,
            CountDownLatch candidatesSelected
        ) {
            super(dataSource);
            this.candidatesSelected = candidatesSelected;
        }

        @Override
        public <T> List<T> queryForList(
            String sql,
            SqlParameterSource parameterSource,
            Class<T> elementType
        ) {
            List<T> rows = super.queryForList(sql, parameterSource, elementType);
            if (
                sql.contains("FROM visualization_bim_lw_jobs job")
                && sql.contains("job.status = 'RETRYABLE_FAILED'")
                && !rows.isEmpty()
            ) {
                candidatesSelected.countDown();
                try {
                    if (!candidatesSelected.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                            "Timed out waiting for both BIM-LW retry coordinators"
                        );
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                        "Interrupted while coordinating BIM-LW retries",
                        exception
                    );
                }
            }
            return rows;
        }
    }

    private record CanonicalFixture(
        long projectId,
        long fileId,
        long modelId,
        long revisionId,
        long sourceObjectVersionId,
        long revisionObjectId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String sourceChecksum,
        long sourceSize
    ) {
    }

    private record RolloutFixture(
        long cohortId,
        long cohortVersion,
        long projectId,
        long admissionId
    ) {
    }
}
