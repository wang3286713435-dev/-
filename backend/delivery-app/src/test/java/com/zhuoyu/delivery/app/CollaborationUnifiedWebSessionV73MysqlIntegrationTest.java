package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CollaborationUnifiedWebSessionV73MysqlIntegrationTest {

    private static final List<String> PERMISSIONS = List.of(
        "COLLAB:ENTER:PROJECT",
        "TEAM:VIEW:PROJECT",
        "TEAM:MANAGE:PROJECT",
        "CHAT:VIEW:PROJECT",
        "CHAT:SEND:PROJECT",
        "CHAT:MENTION:PROJECT",
        "FILE:LIST:PROJECT",
        "FILE:VIEW:PROJECT",
        "FILE:DOWNLOAD:PROJECT",
        "FILE:SHARE:PROJECT",
        "BIM:LIST:PROJECT",
        "BIM:VIEW_METADATA:PROJECT",
        "BIM:SHARE:PROJECT",
        "DRAWING:VIEW:PROJECT",
        "DRAWING:DOWNLOAD:PROJECT",
        "BIM:VIEW_LIGHTWEIGHT:PROJECT",
        "BIM:DOWNLOAD_IFC:PROJECT",
        "BIM:DOWNLOAD_RVT:PROJECT",
        "COLLAB_AUDIT:VIEW:PROJECT"
    );

    @Test
    @EnabledIfEnvironmentVariable(named = "COLLAB_WEB_SESSION_TEST_URL", matches = ".+")
    void v71UpgradeCreatesTheLedgerAndRevokesEveryLegacyBrowserCredential() {
        String url = requiredEnvironment("COLLAB_WEB_SESSION_TEST_URL");
        String username = requiredEnvironment("COLLAB_WEB_SESSION_TEST_USERNAME");
        String password = requiredEnvironment("COLLAB_WEB_SESSION_TEST_PASSWORD");

        migrate(url, username, password, "71");
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        long userId = requiredLong(jdbc, "SELECT MIN(id) FROM core_users");
        long projectId = requiredLong(jdbc, "SELECT MIN(id) FROM core_projects");

        jdbc.update("""
            INSERT INTO collab_project_spaces (project_id, status, initialized_by)
            VALUES (?, 'ACTIVE', ?)
            ON DUPLICATE KEY UPDATE status = 'ACTIVE'
            """, projectId, userId);
        jdbc.update("""
            INSERT INTO collab_project_members (
                project_id, user_id, member_type, status, auth_version, invited_by
            ) VALUES (?, ?, 'INTERNAL', 'ACTIVE', 1, ?)
            ON DUPLICATE KEY UPDATE status = 'ACTIVE', auth_version = 1
            """, projectId, userId, userId);
        long memberId = jdbc.queryForObject("""
            SELECT id FROM collab_project_members WHERE project_id = ? AND user_id = ?
            """, Long.class, projectId, userId);

        jdbc.update("""
            INSERT INTO collab_launch_tickets (
                token_hash, user_id, project_id, target, target_path, status, expires_at
            ) VALUES (?, ?, ?, 'FILES', '/files', 'ISSUED', DATE_ADD(NOW(), INTERVAL 1 HOUR))
            """, "a".repeat(43), userId, projectId);
        jdbc.update("""
            INSERT INTO collab_lobby_sessions (token_hash, user_id, status, expires_at)
            VALUES (?, ?, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 1 HOUR))
            """, "b".repeat(43), userId);
        jdbc.update("""
            INSERT INTO collab_workspace_sessions (
                token_hash, user_id, project_id, member_id, member_auth_version,
                status, expires_at
            ) VALUES (?, ?, ?, ?, 1, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 1 HOUR))
            """, "c".repeat(43), userId, projectId, memberId);
        long workspaceSessionId = requiredLong(jdbc, """
            SELECT MAX(id) FROM collab_workspace_sessions
            """);
        jdbc.update("""
            INSERT INTO collab_model_upload_sessions (
                id, project_id, member_id, user_id, member_auth_version,
                workspace_session_id, idempotency_key, request_digest,
                declared_name, declared_content_type, declared_size_bytes,
                upload_ticket_hash, upload_ticket_expires_at, status, expires_at
            ) VALUES (
                '00000000-0000-0000-0000-000000000072', ?, ?, ?, 1,
                ?, 'legacy-upload', ?, 'legacy.ifc', 'application/octet-stream', 16,
                ?, DATE_ADD(NOW(), INTERVAL 1 HOUR), 'PREPARED',
                DATE_ADD(NOW(), INTERVAL 1 HOUR)
            )
            """, projectId, memberId, userId, workspaceSessionId,
            "d".repeat(64), "e".repeat(43));

        migrate(url, username, password, "73");

        assertThat(status(jdbc, "collab_launch_tickets")).isEqualTo("REVOKED");
        assertThat(status(jdbc, "collab_lobby_sessions")).isEqualTo("REVOKED");
        assertThat(status(jdbc, "collab_workspace_sessions")).isEqualTo("REVOKED");
        assertThat(status(jdbc, "collab_model_upload_sessions")).isEqualTo("ABORTED");
        assertThat(requiredLong(jdbc, """
            SELECT COUNT(*) FROM collab_model_upload_sessions
            WHERE status = 'ABORTED' AND aborted_at IS NOT NULL
            """)).isEqualTo(1);
        assertThat(requiredLong(jdbc, """
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name IN (
                  'collab_launch_tickets',
                  'collab_lobby_sessions',
                  'collab_workspace_sessions'
              )
              AND column_name IN ('web_session_id', 'account_auth_version', 'audience')
            """)).isEqualTo(9);
        assertThat(requiredLong(jdbc, """
            SELECT COUNT(*) FROM core_permissions
            WHERE code IN (%s) AND deleted = 0
            """.formatted(PERMISSIONS.stream().map(code -> "'" + code + "'").reduce(
            (left, right) -> left + "," + right
            ).orElseThrow()))).isEqualTo(PERMISSIONS.size());
        assertThat(requiredLong(jdbc, """
            SELECT COUNT(*) FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'collab_workspace_sessions'
              AND index_name = 'uk_collab_workspace_sid_project'
              AND non_unique = 0
            """)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class)).isEqualTo("73");
    }

    private static String status(JdbcTemplate jdbc, String table) {
        return jdbc.queryForObject("SELECT status FROM " + table + " ORDER BY id DESC LIMIT 1", String.class);
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        if (value == null) throw new IllegalStateException("Required test fixture is missing");
        return value;
    }

    private static void migrate(
        String url,
        String username,
        String password,
        String target
    ) {
        FluentConfiguration configuration = Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) configuration.target(target);
        configuration.load().migrate();
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
