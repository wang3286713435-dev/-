package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.app.bimlw.BimWorkerNodeActivationMaintenanceService;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerNodeActivationMaintenanceRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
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

@EnabledIfEnvironmentVariable(named = "BIM_LW_V106_FRESH_MYSQL_URL", matches = ".+")
class BimWorkerNodeActivationMaintenanceMysqlIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-08-29T06:00:00Z");
    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate sql;

    @BeforeAll
    static void connect() {
        dataSource = new DriverManagerDataSource(
            required("BIM_LW_V106_FRESH_MYSQL_URL"),
            required("BIM_LW_V106_MYSQL_USER"),
            required("BIM_LW_V106_MYSQL_PASSWORD")
        );
        sql = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void cleanFixtureNamespace() {
        sql.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("SET FOREIGN_KEY_CHECKS = 0");
                statement.execute("DELETE FROM visualization_bim_worker_attempt_bindings WHERE node_id BETWEEN 964000 AND 965000");
                statement.execute("DELETE FROM visualization_bim_lw_attempts WHERE id BETWEEN 964000 AND 965000");
                statement.execute("DELETE FROM visualization_bim_lw_jobs WHERE id BETWEEN 964000 AND 965000");
                statement.execute("DELETE FROM visualization_bim_worker_node_certificates WHERE node_id BETWEEN 964000 AND 965000");
                statement.execute("DELETE FROM visualization_bim_worker_nodes WHERE id BETWEEN 964000 AND 965000");
                statement.execute("""
                    DELETE FROM core_audit_logs
                    WHERE action_code = 'bim-lw-v2.worker-node.activated'
                      AND CAST(target_id AS UNSIGNED) BETWEEN 964000 AND 965000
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
    void activatesTheExactPausedNodeOnceAndAuditsTheReplayFence() {
        Fixture fixture = Fixture.insert(sql, 964100L);
        var service = service();

        assertThat(service.activate(fixture.command(), 1L).changed()).isTrue();
        assertThat(service.activate(fixture.command(), 1L).changed()).isFalse();

        assertThat(fixture.state(sql)).isEqualTo("ACTIVE|8|1");
        assertThat(fixture.auditCount(sql)).isEqualTo(1L);
    }

    @Test
    void rejectsMissingCertificateAndActiveBindingWithoutPartialActivation() {
        Fixture missingCertificate = Fixture.insert(sql, 964200L);
        sql.update(
            "DELETE FROM visualization_bim_worker_node_certificates WHERE node_id = ?",
            missingCertificate.nodeId()
        );

        assertThatThrownBy(() -> service().activate(
            missingCertificate.command(), 1L
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("certificate");
        assertThat(missingCertificate.state(sql)).isEqualTo("PAUSED|7|1");

        Fixture activeBinding = Fixture.insert(sql, 964300L);
        activeBinding.insertActiveBinding(sql);
        assertThatThrownBy(() -> service().activate(
            activeBinding.command(), 1L
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("binding");
        assertThat(activeBinding.state(sql)).isEqualTo("PAUSED|7|1");
    }

    @Test
    void auditFailureRollsBackTheNodeActivation() {
        Fixture fixture = Fixture.insert(sql, 964400L);
        String trigger = "reject_node_activation_audit_" + fixture.nodeId();
        sql.execute("""
            CREATE TRIGGER %s BEFORE INSERT ON core_audit_logs
            FOR EACH ROW SIGNAL SQLSTATE '45000'
              SET MESSAGE_TEXT = 'forced node activation audit failure'
            """.formatted(trigger));
        try {
            assertThatThrownBy(() -> service().activate(fixture.command(), 1L))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("forced node activation audit failure");
            assertThat(fixture.state(sql)).isEqualTo("PAUSED|7|1");
            assertThat(fixture.auditCount(sql)).isZero();
        } finally {
            sql.execute("DROP TRIGGER " + trigger);
        }
    }

    private static BimWorkerNodeActivationMaintenanceService service() {
        var target = new BimWorkerNodeActivationMaintenanceService(
            new BimWorkerNodeActivationMaintenanceRepository(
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
        return (BimWorkerNodeActivationMaintenanceService) proxy.getProxy();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record Fixture(
        long nodeId,
        String nodeHandle,
        long certificateId,
        String idempotencyKey
    ) {
        static Fixture insert(JdbcTemplate sql, long base) {
            Fixture fixture = new Fixture(
                base, "bimnode_" + digest("node-" + base), base + 1,
                digest("node-activation-" + base)
            );
            sql.update("""
                INSERT INTO visualization_bim_worker_nodes (
                    id, node_handle, display_name, node_kind, status,
                    max_concurrency, row_version
                ) VALUES (?, ?, 'node activation fixture',
                          'WINDOWS_ONE_STOP', 'PAUSED', 1, 7)
                """, fixture.nodeId(), fixture.nodeHandle());
            sql.update("""
                INSERT INTO visualization_bim_worker_node_certificates (
                    id, node_id, certificate_fingerprint_sha256,
                    certificate_serial_digest, state, valid_from, valid_until
                ) VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)
                """, fixture.certificateId(), fixture.nodeId(),
                digest("fingerprint-" + base), digest("serial-" + base),
                Timestamp.from(NOW.minusSeconds(3600)),
                Timestamp.from(NOW.plusSeconds(3600)));
            return fixture;
        }

        BimWorkerNodeActivationMaintenanceRepository.ActivationCommand command() {
            return new BimWorkerNodeActivationMaintenanceRepository.ActivationCommand(
                nodeId, nodeHandle, 7L, 1, idempotencyKey
            );
        }

        String state(JdbcTemplate sql) {
            return sql.queryForObject("""
                SELECT CONCAT(status, '|', row_version, '|', max_concurrency)
                FROM visualization_bim_worker_nodes WHERE id = ?
                """, String.class, nodeId);
        }

        long auditCount(JdbcTemplate sql) {
            Long count = sql.queryForObject("""
                SELECT COUNT(*) FROM core_audit_logs
                WHERE action_code = 'bim-lw-v2.worker-node.activated'
                  AND target_id = ?
                """, Long.class, String.valueOf(nodeId));
            return count == null ? -1 : count;
        }

        void insertActiveBinding(JdbcTemplate sql) {
            sql.execute((ConnectionCallback<Void>) connection -> {
                try (var foreignKeys = connection.createStatement()) {
                    foreignKeys.execute("SET FOREIGN_KEY_CHECKS = 0");
                }
                try (var insert = connection.prepareStatement("""
                    INSERT INTO visualization_bim_worker_attempt_bindings (
                        id, job_id, attempt_id, project_id, node_id,
                        attempt_handle, credential_hash, fencing_token_digest,
                        attempt_lease_epoch, lease_owner, lease_expires_at,
                        state, row_version
                    ) VALUES (?, ?, ?, 505, ?, ?, ?, ?, 1, 'fixture', ?,
                              'ACTIVE', 0)
                    """)) {
                    insert.setLong(1, nodeId + 12);
                    insert.setLong(2, nodeId + 10);
                    insert.setLong(3, nodeId + 11);
                    insert.setLong(4, nodeId);
                    insert.setString(5,
                        "bimattempt_" + digest("binding-" + nodeId));
                    insert.setString(6, digest("credential-" + nodeId));
                    insert.setString(7, digest("binding-fence-" + nodeId));
                    insert.setTimestamp(8,
                        Timestamp.from(NOW.plusSeconds(300)));
                    insert.executeUpdate();
                } finally {
                    try (var foreignKeys = connection.createStatement()) {
                        foreignKeys.execute("SET FOREIGN_KEY_CHECKS = 1");
                    }
                }
                return null;
            });
        }
    }
}
