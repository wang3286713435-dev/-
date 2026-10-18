package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.app.bimlw.BimWorkerStaleBindingMaintenanceService;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerStaleBindingMaintenanceRepository;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

@EnabledIfEnvironmentVariable(named = "BIM_LW_V96_FRESH_MYSQL_URL", matches = ".+")
class BimWorkerStaleBindingMaintenanceMysqlIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-08-14T00:00:00Z");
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
                statement.execute("DELETE FROM visualization_bim_worker_binding_maintenance_events WHERE binding_id BETWEEN 960000 AND 961000");
                statement.execute("DELETE FROM visualization_bim_worker_terminal_cleanup_acknowledgements WHERE binding_id BETWEEN 960000 AND 961000");
                statement.execute("DELETE FROM visualization_bim_worker_terminal_cleanup_authorizations WHERE binding_id BETWEEN 960000 AND 961000");
                statement.execute("DELETE FROM visualization_bim_worker_request_replays WHERE id BETWEEN 960000 AND 961000");
                statement.execute("DELETE FROM visualization_bim_worker_attempt_bindings WHERE id BETWEEN 960000 AND 961000");
                statement.execute("DELETE FROM visualization_bim_lw_attempts WHERE id BETWEEN 960000 AND 961000");
                statement.execute("DELETE FROM visualization_bim_lw_jobs WHERE id BETWEEN 960000 AND 961000");
                statement.execute("DELETE FROM visualization_bim_worker_nodes WHERE id BETWEEN 960000 AND 961000");
                statement.execute("DELETE FROM core_audit_logs WHERE action_code = 'bim-lw-v2.worker-binding.revoked' AND CAST(target_id AS UNSIGNED) BETWEEN 960000 AND 961000");
            } finally {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET FOREIGN_KEY_CHECKS = 1");
                }
            }
            return null;
        });
    }

    @Test
    void revokesOnceAndPersistsBothMaintenanceAndApplicationAudits() {
        Fixture fixture = Fixture.insert(sql, 960100L);
        var service = service();

        assertThat(service.repair(fixture.command(), null).changed()).isTrue();
        assertThat(service.repair(fixture.command(), null).changed()).isFalse();

        assertThat(fixture.state(sql)).isEqualTo(
            "REVOKED|STALE_TERMINAL_CLEANUP_ACKNOWLEDGED|1"
        );
        assertThat(sql.queryForObject("""
            SELECT COUNT(*) FROM visualization_bim_worker_binding_maintenance_events
            WHERE binding_id = ? AND idempotency_key = ?
            """, Long.class, fixture.bindingId(), fixture.idempotencyKey())).isEqualTo(1L);
        assertThat(sql.queryForObject("""
            SELECT COUNT(*) FROM core_audit_logs
            WHERE action_code = 'bim-lw-v2.worker-binding.revoked'
              AND target_id = ?
            """, Long.class, String.valueOf(fixture.bindingId()))).isEqualTo(1L);
    }

    @Test
    void idempotentReplayRequiresTheBindingToRemainRevoked() {
        Fixture fixture = Fixture.insert(sql, 960150L);
        var service = service();
        assertThat(service.repair(fixture.command(), null).changed()).isTrue();
        sql.update("""
            UPDATE visualization_bim_worker_attempt_bindings
            SET state = 'ACTIVE', revoked_at = NULL, revocation_reason_code = NULL
            WHERE id = ?
            """, fixture.bindingId());

        assertThatThrownBy(() -> service.repair(fixture.command(), null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("idempotent replay state mismatch");
    }

    @Test
    void idempotentReplayRejectsAChangedExpectedRowVersion() {
        Fixture fixture = Fixture.insert(sql, 960175L);
        var service = service();
        assertThat(service.repair(fixture.command(), null).changed()).isTrue();
        var changedExpectation = new BimWorkerStaleBindingMaintenanceRepository.RepairCommand(
            fixture.bindingId(), fixture.projectId(), fixture.jobId(),
            fixture.attemptId(), fixture.command().rowVersion() + 1,
            fixture.idempotencyKey()
        );

        assertThatThrownBy(() -> service.repair(changedExpectation, null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("idempotency scope mismatch");
    }

    @Test
    void auditFailureRollsBackTheBindingAndMaintenanceEvent() {
        Fixture fixture = Fixture.insert(sql, 960200L);
        String trigger = "reject_binding_audit_" + fixture.bindingId();
        sql.execute("""
            CREATE TRIGGER %s BEFORE INSERT ON core_audit_logs
            FOR EACH ROW SIGNAL SQLSTATE '45000'
              SET MESSAGE_TEXT = 'forced binding audit failure'
            """.formatted(trigger));
        try {
            assertThatThrownBy(() -> service().repair(fixture.command(), null))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("forced binding audit failure");
            assertThat(fixture.state(sql)).isEqualTo("ACTIVE|null|0");
            assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM visualization_bim_worker_binding_maintenance_events
                WHERE binding_id = ?
                """, Long.class, fixture.bindingId())).isZero();
        } finally {
            sql.execute("DROP TRIGGER " + trigger);
        }
    }

    @Test
    void concurrentRowVersionChangeFailsWithoutPartialRevocation() throws Exception {
        Fixture fixture = Fixture.insert(sql, 960300L);
        try (Connection blocker = dataSource.getConnection();
             var executor = Executors.newSingleThreadExecutor()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.prepareStatement("""
                UPDATE visualization_bim_worker_attempt_bindings
                SET row_version = row_version + 1 WHERE id = ?
                """)) {
                statement.setLong(1, fixture.bindingId());
                statement.executeUpdate();
            }
            var contender = executor.submit(() -> service().repair(fixture.command(), null));
            Thread.sleep(150L);
            assertThat(contender.isDone()).isFalse();
            blocker.commit();
            assertThatThrownBy(() -> contender.get(5, TimeUnit.SECONDS))
                .hasRootCauseMessage(
                    "BIM worker stale binding maintenance rejected: exact binding scope drifted"
                );
        }
        assertThat(fixture.state(sql)).isEqualTo("ACTIVE|null|1");
    }

    private static BimWorkerStaleBindingMaintenanceService service() {
        var target = new BimWorkerStaleBindingMaintenanceService(
            new BimWorkerStaleBindingMaintenanceRepository(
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
        return (BimWorkerStaleBindingMaintenanceService) proxy.getProxy();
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
        String idempotencyKey
    ) {
        static Fixture insert(JdbcTemplate sql, long base) {
            long projectId = base + 1;
            long jobId = base + 2;
            long attemptId = base + 3;
            long nodeId = base + 4;
            long bindingId = base + 5;
            long replayId = base + 6;
            long authorizationId = base + 7;
            String idempotency = digest("idempotency-" + base);
            Fixture fixture = new Fixture(
                bindingId, projectId, jobId, attemptId, idempotency
            );
            sql.execute((ConnectionCallback<Void>) connection -> {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET FOREIGN_KEY_CHECKS = 0");
                }
                try (var insertJob = connection.prepareStatement("""
                    INSERT INTO visualization_bim_lw_jobs (
                        id, job_key, project_id, model_id, file_id, revision_id,
                        source_revision_object_id, source_object_version_id,
                        desired_profile, package_schema_version,
                        desired_worker_build_id, desired_converter_version,
                        desired_config_hash, target_generation,
                        source_checksum, source_size_bytes, source_mime_type,
                        status
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'BIM_VIEW',
                              'bim-lw-artifact-set/test', 'worker', 'converter',
                              ?, 1, ?, 1, 'application/ifc', 'RETRYABLE_FAILED')
                    """)) {
                    insertJob.setLong(1, jobId);
                    insertJob.setString(2, digest("job-" + base));
                    insertJob.setLong(3, projectId);
                    insertJob.setLong(4, base + 10);
                    insertJob.setLong(5, base + 11);
                    insertJob.setLong(6, base + 12);
                    insertJob.setLong(7, base + 13);
                    insertJob.setLong(8, base + 14);
                    insertJob.setString(9, digest("desired-config-" + base));
                    insertJob.setString(10, digest("source-" + base));
                    insertJob.executeUpdate();
                }
                try (var insertNode = connection.prepareStatement("""
                    INSERT INTO visualization_bim_worker_nodes (
                        id, node_handle, display_name, node_kind, status,
                        max_concurrency
                    ) VALUES (?, ?, 'isolated maintenance fixture',
                              'WINDOWS_ONE_STOP', 'PAUSED', 1)
                    """)) {
                    insertNode.setLong(1, nodeId);
                    insertNode.setString(2, "bimnode_" + digest("node-" + base));
                    insertNode.executeUpdate();
                }
                try (var insertAttempt = connection.prepareStatement("""
                    INSERT INTO visualization_bim_lw_attempts (
                        id, job_id, attempt_no, provider_id, worker_build_id,
                        converter_version, provider_version, config_digest,
                        status, lease_epoch,
                        fencing_token, finished_at
                    ) VALUES (?, ?, 1, 'IFC_OPEN_SOURCE', 'worker',
                              'converter', 'provider', ?,
                              'RETRYABLE_FAILED', 1, ?, UTC_TIMESTAMP(6))
                    """)) {
                    insertAttempt.setLong(1, attemptId);
                    insertAttempt.setLong(2, jobId);
                    insertAttempt.setString(3, digest("config-" + base));
                    insertAttempt.setString(4, digest("fence-" + base));
                    insertAttempt.executeUpdate();
                }
                try (var insertBinding = connection.prepareStatement("""
                    INSERT INTO visualization_bim_worker_attempt_bindings (
                        id, job_id, attempt_id, project_id, node_id,
                        attempt_handle, credential_hash, fencing_token_digest,
                        attempt_lease_epoch, lease_owner, lease_expires_at,
                        state, row_version
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 'finished-worker',
                              ?, 'ACTIVE', 0)
                    """)) {
                    insertBinding.setLong(1, bindingId);
                    insertBinding.setLong(2, jobId);
                    insertBinding.setLong(3, attemptId);
                    insertBinding.setLong(4, projectId);
                    insertBinding.setLong(5, nodeId);
                    insertBinding.setString(6, "bimattempt_" + digest("attempt-" + base));
                    insertBinding.setString(7, digest("credential-" + base));
                    insertBinding.setString(8, digest("binding-fence-" + base));
                    insertBinding.setTimestamp(9, java.sql.Timestamp.from(NOW.minusSeconds(60)));
                    insertBinding.executeUpdate();
                }
                try (var insertAck = connection.prepareStatement("""
                    INSERT INTO visualization_bim_worker_terminal_cleanup_acknowledgements (
                        id, request_replay_id, authorization_id, binding_id,
                        job_id, attempt_id, project_id, node_id, receipt_handle,
                        result, evidence_digest, completed_at, received_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'DELETED', ?, ?, ?)
                    """)) {
                    insertAck.setLong(1, base + 8);
                    insertAck.setLong(2, replayId);
                    insertAck.setLong(3, authorizationId);
                    insertAck.setLong(4, bindingId);
                    insertAck.setLong(5, jobId);
                    insertAck.setLong(6, attemptId);
                    insertAck.setLong(7, projectId);
                    insertAck.setLong(8, nodeId);
                    insertAck.setString(9,
                        "bimattemptcleanupack_" + digest("ack-" + base));
                    insertAck.setString(10, digest("evidence-" + base));
                    insertAck.setTimestamp(11,
                        java.sql.Timestamp.from(NOW.minusSeconds(90)));
                    insertAck.setTimestamp(12,
                        java.sql.Timestamp.from(NOW.minusSeconds(89)));
                    insertAck.executeUpdate();
                } finally {
                    try (var statement = connection.createStatement()) {
                        statement.execute("SET FOREIGN_KEY_CHECKS = 1");
                    }
                }
                return null;
            });
            return fixture;
        }

        BimWorkerStaleBindingMaintenanceRepository.RepairCommand command() {
            return new BimWorkerStaleBindingMaintenanceRepository.RepairCommand(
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
