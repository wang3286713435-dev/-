package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.app.bimlw.BimWorkerSucceededBindingMaintenanceService;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerSucceededBindingMaintenanceRepository;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

@EnabledIfEnvironmentVariable(named = "BIM_LW_V96_FRESH_MYSQL_URL", matches = ".+")
class BimWorkerSucceededBindingMaintenanceMysqlIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-08-29T00:00:00Z");
    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate sql;

    @BeforeAll
    static void connect() {
        dataSource = new DriverManagerDataSource(
            required("BIM_LW_V96_FRESH_MYSQL_URL"),
            required("BIM_LW_V96_MYSQL_USER"),
            required("BIM_LW_V96_MYSQL_PASSWORD")
        );
        sql = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void cleanFixtureNamespace() {
        sql.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("SET FOREIGN_KEY_CHECKS = 0");
                statement.execute("DELETE FROM visualization_bim_worker_binding_maintenance_events WHERE binding_id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_worker_upload_publications WHERE session_id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_worker_upload_members WHERE session_id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_worker_upload_sessions WHERE id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_lw_ready_pointers WHERE id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_lw_artifact_slots WHERE id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_lw_artifact_sets WHERE id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_worker_attempt_bindings WHERE id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_lw_attempts WHERE id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_lw_jobs WHERE id BETWEEN 962000 AND 963000");
                statement.execute("DELETE FROM visualization_bim_worker_nodes WHERE id BETWEEN 962000 AND 963000");
                statement.execute("""
                    DELETE FROM core_audit_logs
                    WHERE action_code = 'bim-lw-v2.worker-binding.revoked'
                      AND CAST(target_id AS UNSIGNED) BETWEEN 962000 AND 963000
                    """);
            } finally {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET FOREIGN_KEY_CHECKS = 1");
                }
            }
            return null;
        });
    }

    @Test
    void revokesAnExactSucceededReadyPublicationOnceWithBothAudits() {
        Fixture fixture = Fixture.insert(sql, 962100L);
        var service = service();

        assertThat(service.repair(fixture.command(), null).changed()).isTrue();
        assertThat(service.repair(fixture.command(), null).changed()).isFalse();

        assertThat(fixture.state(sql)).isEqualTo(
            "REVOKED|STALE_SUCCEEDED_PUBLICATION_FINALIZED|1"
        );
        assertThat(sql.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_worker_binding_maintenance_events
            WHERE binding_id = ? AND idempotency_key = ?
              AND reason_code = 'STALE_SUCCEEDED_PUBLICATION_FINALIZED'
            """, Long.class, fixture.bindingId(), fixture.idempotencyKey()))
            .isEqualTo(1L);
        assertThat(sql.queryForObject("""
            SELECT COUNT(*) FROM core_audit_logs
            WHERE action_code = 'bim-lw-v2.worker-binding.revoked'
              AND target_id = ?
            """, Long.class, String.valueOf(fixture.bindingId())))
            .isEqualTo(1L);
        assertThat(fixture.businessCounts(sql)).isEqualTo("1|1|1|1");
    }

    @Test
    void rejectsAnUnfinishedPublicationWithoutChangingTheBinding() {
        Fixture fixture = Fixture.insert(sql, 962200L);
        sql.update("""
            UPDATE visualization_bim_worker_upload_publications
            SET state = 'OUTCOME_UNKNOWN', artifact_set_id = NULL,
                safe_reason_code = 'PUBLICATION_OUTCOME_UNKNOWN'
            WHERE session_id = ?
            """, fixture.uploadSessionId());

        assertThatThrownBy(() -> service().repair(fixture.command(), null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("accepted publication");
        assertThat(fixture.state(sql)).isEqualTo("ACTIVE|null|0");
        assertThat(fixture.businessCounts(sql)).isEqualTo("1|1|1|1");
    }

    @Test
    void applicationAuditFailureRollsBackTheBindingAndMaintenanceEvent() {
        Fixture fixture = Fixture.insert(sql, 962300L);
        String trigger = "reject_succeeded_binding_audit_" + fixture.bindingId();
        sql.execute("""
            CREATE TRIGGER %s BEFORE INSERT ON core_audit_logs
            FOR EACH ROW SIGNAL SQLSTATE '45000'
              SET MESSAGE_TEXT = 'forced succeeded binding audit failure'
            """.formatted(trigger));
        try {
            assertThatThrownBy(() -> service().repair(fixture.command(), null))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("forced succeeded binding audit failure");
            assertThat(fixture.state(sql)).isEqualTo("ACTIVE|null|0");
            assertThat(sql.queryForObject("""
                SELECT COUNT(*)
                FROM visualization_bim_worker_binding_maintenance_events
                WHERE binding_id = ?
                """, Long.class, fixture.bindingId())).isZero();
        } finally {
            sql.execute("DROP TRIGGER " + trigger);
        }
    }

    private static BimWorkerSucceededBindingMaintenanceService service() {
        var target = new BimWorkerSucceededBindingMaintenanceService(
            new BimWorkerSucceededBindingMaintenanceRepository(
                new NamedParameterJdbcTemplate(dataSource)
            ),
            new AuditLogApplicationService(
                new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)),
                new ObjectMapper()
            ),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
            new DataSourceTransactionManager(dataSource),
            new AnnotationTransactionAttributeSource()
        ));
        return (BimWorkerSucceededBindingMaintenanceService) proxy.getProxy();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record Fixture(
        long bindingId,
        long projectId,
        long jobId,
        long attemptId,
        long nodeId,
        long artifactSetId,
        long readyPointerId,
        long uploadSessionId,
        String idempotencyKey
    ) {
        static Fixture insert(JdbcTemplate sql, long base) {
            Fixture fixture = new Fixture(
                base + 5, base + 1, base + 2, base + 3, base + 4,
                base + 6, base + 7, base + 8,
                digest("succeeded-binding-maintenance-" + base)
            );
            sql.execute((ConnectionCallback<Void>) connection -> {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET FOREIGN_KEY_CHECKS = 0");
                }
                fixture.insertCore(connection, base);
                fixture.insertPublication(connection, base);
                try (var statement = connection.createStatement()) {
                    statement.execute("SET FOREIGN_KEY_CHECKS = 1");
                }
                return null;
            });
            return fixture;
        }

        private void insertCore(Connection connection, long base) throws java.sql.SQLException {
            try (var insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_lw_jobs (
                    id, job_key, project_id, model_id, file_id, revision_id,
                    source_revision_object_id, source_object_version_id,
                    desired_profile, package_schema_version,
                    desired_worker_build_id, desired_converter_version,
                    desired_config_hash, target_generation,
                    source_checksum, source_size_bytes, source_mime_type, status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'BIM_VIEW',
                          'bim-lw-artifact-set/test', 'worker', 'converter',
                          ?, 1, ?, 1, 'application/ifc', 'READY')
                """)) {
                insert.setLong(1, jobId);
                insert.setString(2, digest("job-" + base));
                insert.setLong(3, projectId);
                insert.setLong(4, base + 10);
                insert.setLong(5, base + 11);
                insert.setLong(6, base + 12);
                insert.setLong(7, base + 13);
                insert.setLong(8, base + 14);
                insert.setString(9, digest("config-" + base));
                insert.setString(10, digest("source-" + base));
                insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_worker_nodes (
                    id, node_handle, display_name, node_kind, status,
                    max_concurrency, last_seen_at
                ) VALUES (?, ?, 'succeeded maintenance fixture',
                          'WINDOWS_ONE_STOP', 'PAUSED', 1, ?)
                """)) {
                insert.setLong(1, nodeId);
                insert.setString(2, "bimnode_" + digest("node-" + base));
                insert.setTimestamp(3, java.sql.Timestamp.from(NOW.minusSeconds(3600)));
                insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_lw_attempts (
                    id, job_id, attempt_no, provider_id, worker_build_id,
                    converter_version, provider_version, config_digest,
                    status, lease_epoch, fencing_token, finished_at
                ) VALUES (?, ?, 1, 'IFC_OPEN_SOURCE', 'worker', 'converter',
                          'provider', ?, 'SUCCEEDED', 1, ?, ?)
                """)) {
                insert.setLong(1, attemptId);
                insert.setLong(2, jobId);
                insert.setString(3, digest("attempt-config-" + base));
                insert.setString(4, digest("attempt-fence-" + base));
                insert.setTimestamp(5, java.sql.Timestamp.from(NOW.minusSeconds(3500)));
                insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_worker_attempt_bindings (
                    id, job_id, attempt_id, project_id, node_id,
                    attempt_handle, credential_hash, fencing_token_digest,
                    attempt_lease_epoch, lease_owner, lease_expires_at,
                    state, row_version
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 'finished-worker', ?,
                          'ACTIVE', 0)
                """)) {
                insert.setLong(1, bindingId);
                insert.setLong(2, jobId);
                insert.setLong(3, attemptId);
                insert.setLong(4, projectId);
                insert.setLong(5, nodeId);
                insert.setString(6, "bimattempt_" + digest("attempt-" + base));
                insert.setString(7, digest("credential-" + base));
                insert.setString(8, digest("binding-fence-" + base));
                insert.setTimestamp(9, java.sql.Timestamp.from(NOW.minusSeconds(1800)));
                insert.executeUpdate();
            }
        }

        private void insertPublication(Connection connection, long base) throws java.sql.SQLException {
            long modelId = base + 10;
            long fileId = base + 11;
            long revisionId = base + 12;
            long objectVersionId = base + 14;
            try (var insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_lw_artifact_sets (
                    id, job_id, attempt_id, project_id, model_id, file_id,
                    revision_id, source_object_version_id, desired_profile,
                    artifact_set_digest, manifest_storage_object_id,
                    manifest_checksum, manifest_size_bytes, status, ready_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'BIM_VIEW', ?, ?, ?, 1,
                          'READY', ?)
                """)) {
                insert.setLong(1, artifactSetId);
                insert.setLong(2, jobId);
                insert.setLong(3, attemptId);
                insert.setLong(4, projectId);
                insert.setLong(5, modelId);
                insert.setLong(6, fileId);
                insert.setLong(7, revisionId);
                insert.setLong(8, objectVersionId);
                insert.setString(9, digest("artifact-set-" + base));
                insert.setLong(10, base + 900);
                insert.setString(11, digest("manifest-" + base));
                insert.setTimestamp(12, java.sql.Timestamp.from(NOW.minusSeconds(3400)));
                insert.executeUpdate();
            }
            String[] slots = {
                "FRAGMENTS_MODEL", "PROPERTIES", "RELATIONS", "COMPONENT_INDEX",
                "MODEL_METADATA", "QUALITY_REPORT", "THUMBNAIL_IMAGE", "PREVIEW_IMAGE"
            };
            for (int index = 0; index < slots.length; index++) {
                try (var insert = connection.prepareStatement("""
                    INSERT INTO visualization_bim_lw_artifact_slots (
                        id, artifact_set_id, slot_code, storage_object_id,
                        checksum, size_bytes, content_type,
                        verification_status, verified_at
                    ) VALUES (?, ?, ?, ?, ?, 1, 'application/octet-stream',
                              'VERIFIED', ?)
                    """)) {
                    insert.setLong(1, base + 20 + index);
                    insert.setLong(2, artifactSetId);
                    insert.setString(3, slots[index]);
                    insert.setLong(4, base + 920 + index);
                    insert.setString(5, digest("slot-" + base + "-" + index));
                    insert.setTimestamp(6, java.sql.Timestamp.from(NOW.minusSeconds(3400)));
                    insert.executeUpdate();
                }
            }
            try (var insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_lw_ready_pointers (
                    id, project_id, model_id, file_id, revision_id,
                    source_object_version_id, desired_profile, readiness_level,
                    current_artifact_set_id, current_target_generation
                ) VALUES (?, ?, ?, ?, ?, ?, 'BIM_VIEW', 'VISUAL', ?, 1)
                """)) {
                insert.setLong(1, readyPointerId);
                insert.setLong(2, projectId);
                insert.setLong(3, modelId);
                insert.setLong(4, fileId);
                insert.setLong(5, revisionId);
                insert.setLong(6, objectVersionId);
                insert.setLong(7, artifactSetId);
                insert.executeUpdate();
            }
            String commandHandle = "bimcmd_" + digest("command-" + base);
            String batchHandle = "bimbatch_" + digest("batch-" + base);
            try (var insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_worker_upload_sessions (
                    id, binding_id, job_id, attempt_id, project_id, node_id,
                    session_handle, credential_hash, batch_handle,
                    command_handle, inventory_digest, state,
                    expires_at, completed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACCEPTED', ?, ?)
                """)) {
                insert.setLong(1, uploadSessionId);
                insert.setLong(2, bindingId);
                insert.setLong(3, jobId);
                insert.setLong(4, attemptId);
                insert.setLong(5, projectId);
                insert.setLong(6, nodeId);
                insert.setString(7, "bimupload_" + digest("upload-" + base));
                insert.setString(8, digest("upload-credential-" + base));
                insert.setString(9, batchHandle);
                insert.setString(10, commandHandle);
                insert.setString(11, digest("inventory-" + base));
                insert.setTimestamp(12, java.sql.Timestamp.from(NOW.plusSeconds(3600)));
                insert.setTimestamp(13, java.sql.Timestamp.from(NOW.minusSeconds(3400)));
                insert.executeUpdate();
            }
            String[] members = {
                "FRAGMENTS_MODEL", "PROPERTIES", "RELATIONS", "COMPONENT_INDEX",
                "MODEL_METADATA", "QUALITY_REPORT", "THUMBNAIL_IMAGE",
                "PREVIEW_IMAGE", "CANDIDATE_MANIFEST"
            };
            for (int index = 0; index < members.length; index++) {
                try (var insert = connection.prepareStatement("""
                    INSERT INTO visualization_bim_worker_upload_members (
                        session_id, job_id, attempt_id, project_id,
                        command_handle, batch_handle, slot_code, object_handle,
                        declared_size_bytes, declared_sha256, declared_mime_type,
                        actual_size_bytes, actual_sha256, actual_mime_type,
                        next_part_number, next_offset, state, completed_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?,
                              'application/octet-stream', 1, ?,
                              'application/octet-stream', 2, 1, 'VERIFIED', ?)
                    """)) {
                    insert.setLong(1, uploadSessionId);
                    insert.setLong(2, jobId);
                    insert.setLong(3, attemptId);
                    insert.setLong(4, projectId);
                    insert.setString(5, commandHandle);
                    insert.setString(6, batchHandle);
                    insert.setString(7, members[index]);
                    insert.setString(8,
                        "bimuploadobject_" + digest("member-" + base + "-" + index));
                    String checksum = digest("member-sha-" + base + "-" + index);
                    insert.setString(9, checksum);
                    insert.setString(10, checksum);
                    insert.setTimestamp(11, java.sql.Timestamp.from(NOW.minusSeconds(3400)));
                    insert.executeUpdate();
                }
            }
            try (var insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_worker_upload_publications (
                    session_id, job_id, attempt_id, project_id,
                    command_handle, batch_handle, semantic_candidate_digest,
                    state, publication_handle, artifact_set_id,
                    publisher_handle, safe_reason_code, decided_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 'ACCEPTED', ?, ?, ?,
                          'REMOTE_CANDIDATE_ACCEPTED', ?)
                """)) {
                insert.setLong(1, uploadSessionId);
                insert.setLong(2, jobId);
                insert.setLong(3, attemptId);
                insert.setLong(4, projectId);
                insert.setString(5, commandHandle);
                insert.setString(6, batchHandle);
                insert.setString(7, digest("semantic-" + base));
                insert.setString(8,
                    "bimpublication_" + digest("publication-" + base));
                insert.setLong(9, artifactSetId);
                insert.setString(10,
                    "bimpublisher_" + digest("publisher-" + base));
                insert.setTimestamp(11, java.sql.Timestamp.from(NOW.minusSeconds(3400)));
                insert.executeUpdate();
            }
        }

        BimWorkerSucceededBindingMaintenanceRepository.RepairCommand command() {
            return new BimWorkerSucceededBindingMaintenanceRepository.RepairCommand(
                bindingId, projectId, jobId, attemptId, 0L, idempotencyKey
            );
        }

        String state(JdbcTemplate sql) {
            return sql.queryForObject("""
                SELECT CONCAT(state, '|', COALESCE(revocation_reason_code, 'null'),
                              '|', row_version)
                FROM visualization_bim_worker_attempt_bindings WHERE id = ?
                """, String.class, bindingId);
        }

        String businessCounts(JdbcTemplate sql) {
            return sql.queryForObject("""
                SELECT CONCAT(
                    (SELECT COUNT(*) FROM visualization_bim_lw_jobs WHERE id = ?), '|',
                    (SELECT COUNT(*) FROM visualization_bim_lw_attempts WHERE id = ?), '|',
                    (SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets WHERE id = ?), '|',
                    (SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers WHERE id = ?)
                )
                """, String.class, jobId, attemptId, artifactSetId, readyPointerId);
        }

        private static String digest(String value) {
            try {
                return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(
                        value.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    )
                );
            } catch (java.security.NoSuchAlgorithmException exception) {
                throw new IllegalStateException(exception);
            }
        }
    }
}
