package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.app.bimlw.BimLwV2LegacyIfcMimeRepairService;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimLwV2LegacyIfcMimeRepairRepository;
import java.sql.Connection;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

@EnabledIfEnvironmentVariable(named = "BIM_LW_MIME_REPAIR_MYSQL_URL", matches = ".+")
class BimLwV2LegacyIfcMimeRepairMysqlIntegrationTest {

    private static final String CHECKSUM = "7".repeat(64);
    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate sql;

    @BeforeAll
    static void migrate() {
        dataSource = new DriverManagerDataSource(
            required("BIM_LW_MIME_REPAIR_MYSQL_URL"),
            required("BIM_LW_MIME_REPAIR_MYSQL_USER"),
            required("BIM_LW_MIME_REPAIR_MYSQL_PASSWORD")
        );
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
            .cleanDisabled(true).load().migrate();
        sql = new JdbcTemplate(dataSource);
    }

    @Test
    void repairsTheExactUntouchedJobAndReplayIsIdempotent() {
        Fixture fixture = Fixture.insert(sql, "repair");
        var service = service(new AuditLogApplicationService(
            new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)),
            new ObjectMapper()
        ));

        assertThat(service.repair(fixture.command(), null).changed()).isTrue();
        assertThat(service.repair(fixture.command(), null).changed()).isFalse();

        assertThat(fixture.mimeVector(sql)).isEqualTo(
            "application/ifc|application/ifc|application/ifc|application/ifc|application/ifc"
        );
        assertThat(sql.queryForObject("""
            SELECT COUNT(*) FROM core_audit_logs
            WHERE action_code = 'bim-lw-v2.legacy-ifc-mime.repaired'
              AND target_type = 'BIM_LW_JOB' AND target_id = ?
            """, Long.class, String.valueOf(fixture.jobId()))).isEqualTo(1L);
    }

    @Test
    void auditFailureRollsBackEveryMimeMutation() {
        Fixture fixture = Fixture.insert(sql, "rollback");
        String trigger = "reject_bim_mime_audit_" + fixture.jobId();
        sql.execute("""
            CREATE TRIGGER %s BEFORE INSERT ON core_audit_logs
            FOR EACH ROW SIGNAL SQLSTATE '45000'
              SET MESSAGE_TEXT = 'forced BIM MIME audit failure'
            """.formatted(trigger));
        try {
            assertThatThrownBy(() -> service(new AuditLogApplicationService(
                new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)),
                new ObjectMapper()
            )).repair(fixture.command(), null))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("forced BIM MIME audit failure");
            assertThat(fixture.mimeVector(sql)).isEqualTo(
                "application/octet-stream|application/octet-stream|application/octet-stream|"
                    + "application/octet-stream|application/octet-stream"
            );
        } finally {
            sql.execute("DROP TRIGGER " + trigger);
        }
    }

    @Test
    void concurrentStatusChangeCannotProduceAPartialRepair() throws Exception {
        Fixture fixture = Fixture.insert(sql, "race");
        try (Connection blocker = dataSource.getConnection();
             var executor = Executors.newSingleThreadExecutor()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.prepareStatement(
                "UPDATE visualization_bim_lw_jobs SET status='RUNNING' WHERE id=?"
            )) {
                statement.setLong(1, fixture.jobId());
                statement.executeUpdate();
            }
            var contender = executor.submit(() -> service(new AuditLogApplicationService(
                new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)),
                new ObjectMapper()
            )).repair(fixture.command(), null));
            Thread.sleep(150L);
            assertThat(contender.isDone()).isFalse();
            blocker.commit();
            assertThatThrownBy(() -> contender.get(5, TimeUnit.SECONDS))
                .hasRootCauseMessage(
                    "BIM-LW legacy IFC MIME repair rejected: job is no longer PENDING"
                );
        }
        assertThat(fixture.mimeVector(sql)).startsWith("application/octet-stream|");
    }

    private static BimLwV2LegacyIfcMimeRepairService service(
        AuditLogApplicationService audit
    ) {
        var target = new BimLwV2LegacyIfcMimeRepairService(
            new BimLwV2LegacyIfcMimeRepairRepository(
                new NamedParameterJdbcTemplate(dataSource)
            ),
            audit
        );
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
            new DataSourceTransactionManager(dataSource),
            new AnnotationTransactionAttributeSource()
        ));
        return (BimLwV2LegacyIfcMimeRepairService) proxy.getProxy();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }

    private record Fixture(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        long jobId,
        long storageObjectId
    ) {
        static Fixture insert(JdbcTemplate sql, String label) {
            String suffix = label + UUID.randomUUID().toString().replace("-", "");
            sql.update("""
                INSERT INTO core_projects (code, name, industry_type, status, asset_status, deleted)
                VALUES (?, ?, 'BUILDING', 'ACTIVE', 'ACTIVE', 0)
                """, "MIME-" + suffix, "MIME " + suffix);
            long projectId = id(sql, "SELECT id FROM core_projects WHERE code=?", "MIME-" + suffix);
            sql.update("""
                INSERT INTO data_file_resources (
                    project_id, original_name, file_kind, mime_type, size_bytes,
                    storage_uri, storage_provider, checksum, version_no,
                    process_status, source_state, deleted
                ) VALUES (?, 'model.ifc', 'MODEL', 'application/octet-stream', 1024,
                          'object://mime-test', 'MINIO', ?, 'V1', 'PROCESSED',
                          'SOURCE_ACTIVE', 0)
                """, projectId, CHECKSUM);
            long fileId = id(sql,
                "SELECT id FROM data_file_resources WHERE project_id=?", projectId);
            sql.update("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, object_version, checksum,
                    content_type, size_bytes, storage_state, migration_status, deleted
                ) VALUES ('MINIO', 'test', ?, 'version-1', ?,
                          'application/octet-stream', 1024,
                          'OBJECT_STORED', 'COMPLETED', 0)
                """, "mime/" + suffix + "/model.ifc", CHECKSUM);
            long storageObjectId = id(sql,
                "SELECT id FROM data_storage_objects WHERE object_key=?",
                "mime/" + suffix + "/model.ifc");
            sql.update("""
                INSERT INTO data_file_object_versions (
                    file_id, storage_object_id, version_no, active, storage_state,
                    migration_status, checksum, content_type, size_bytes, deleted
                ) VALUES (?, ?, 'V1', 1, 'OBJECT_STORED', 'COMPLETED', ?,
                          'application/octet-stream', 1024, 0)
                """, fileId, storageObjectId, CHECKSUM);
            long objectVersionId = id(sql,
                "SELECT id FROM data_file_object_versions WHERE file_id=?", fileId);
            sql.update("""
                INSERT INTO data_file_revisions (
                    project_id, file_id, revision_no, version_label,
                    source_upload_session_id, original_name, mime_type,
                    size_bytes, checksum, status
                ) VALUES (?, ?, 1, 'V1', ?, 'model.ifc',
                          'application/octet-stream', 1024, ?, 'READY')
                """, projectId, fileId, "mime-session-" + suffix, CHECKSUM);
            long revisionId = id(sql,
                "SELECT id FROM data_file_revisions WHERE file_id=?", fileId);
            sql.update("""
                INSERT INTO data_file_revision_objects (
                    project_id, file_id, revision_id, object_version_id,
                    binding_type, current_read
                ) VALUES (?, ?, ?, ?, 'UPLOAD_SOURCE', 1)
                """, projectId, fileId, revisionId, objectVersionId);
            long revisionObjectId = id(sql,
                "SELECT id FROM data_file_revision_objects WHERE revision_id=?", revisionId);
            sql.update("UPDATE data_file_resources SET current_revision_id=? WHERE id=?",
                revisionId, fileId);
            sql.update("""
                INSERT INTO data_model_integrations (
                    project_id, name, model_file_id, published_revision_id,
                    version_no, status, published_at, deleted
                ) VALUES (?, 'model', ?, ?, 'V1', 'PUBLISHED', NOW(), 0)
                """, projectId, fileId, revisionId);
            long modelId = id(sql,
                "SELECT id FROM data_model_integrations WHERE model_file_id=?", fileId);
            String exactPin = sql.queryForObject(
                "SELECT exact_source_pin FROM data_storage_objects WHERE id=?",
                String.class, storageObjectId);
            sql.update("""
                INSERT INTO visualization_bim_lw_jobs (
                    job_key, project_id, model_id, file_id, revision_id,
                    source_revision_object_id, source_object_version_id,
                    source_storage_object_id, source_physical_object_version_id,
                    desired_profile, package_schema_version,
                    desired_worker_build_id, desired_converter_version,
                    desired_config_hash, target_generation,
                    source_checksum, source_size_bytes, source_mime_type, status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'BIM_VIEW',
                          'bim-lw-artifact-set/3', 'worker', 'converter', ?, 1,
                          ?, 1024, 'application/octet-stream', 'PENDING')
                """, digest(suffix), projectId, modelId, fileId, revisionId,
                revisionObjectId, objectVersionId, storageObjectId, exactPin,
                digest("config-" + suffix), CHECKSUM);
            long jobId = id(sql,
                "SELECT id FROM visualization_bim_lw_jobs WHERE file_id=?", fileId);
            return new Fixture(projectId, modelId, fileId, revisionId,
                revisionObjectId, objectVersionId, jobId, storageObjectId);
        }

        BimLwV2LegacyIfcMimeRepairRepository.RepairCommand command() {
            return new BimLwV2LegacyIfcMimeRepairRepository.RepairCommand(
                jobId, projectId, modelId, fileId, revisionId,
                revisionObjectId, objectVersionId
            );
        }

        String mimeVector(JdbcTemplate sql) {
            return sql.queryForObject("""
                SELECT CONCAT_WS('|', job.source_mime_type, file.mime_type,
                    revision.mime_type, version.content_type, object.content_type)
                FROM visualization_bim_lw_jobs job
                JOIN data_file_resources file ON file.id=job.file_id
                JOIN data_file_revisions revision ON revision.id=job.revision_id
                JOIN data_file_object_versions version
                  ON version.id=job.source_object_version_id
                JOIN data_storage_objects object ON object.id=version.storage_object_id
                WHERE job.id=?
                """, String.class, jobId);
        }

        private static long id(JdbcTemplate sql, String query, Object argument) {
            return sql.queryForObject(query, Long.class, argument);
        }

        private static String digest(String value) {
            try {
                return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                        .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                );
            } catch (java.security.NoSuchAlgorithmException exception) {
                throw new IllegalStateException(exception);
            }
        }
    }
}
