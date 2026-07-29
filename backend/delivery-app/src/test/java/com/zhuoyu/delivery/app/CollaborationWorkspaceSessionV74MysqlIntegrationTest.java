package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CollaborationWorkspaceSessionV74MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "COLLAB_WORKSPACE_SESSION_V74_TEST_URL", matches = ".+")
    void v73UpgradeAllowsOnlyOneWorkspaceForAWebSessionAndProject() {
        String url = requiredEnvironment("COLLAB_WORKSPACE_SESSION_V74_TEST_URL");
        String username = requiredEnvironment("COLLAB_WORKSPACE_SESSION_V74_TEST_USERNAME");
        String password = requiredEnvironment("COLLAB_WORKSPACE_SESSION_V74_TEST_PASSWORD");

        migrate(url, username, password, "73");
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        long userId = requiredLong(jdbc, "SELECT MIN(id) FROM core_users");
        long projectId = requiredLong(jdbc, "SELECT MIN(id) FROM core_projects");
        long authVersion = requiredLong(jdbc, "SELECT auth_version FROM core_users WHERE id = " + userId);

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
        long memberId = requiredLong(jdbc, """
            SELECT id FROM collab_project_members WHERE project_id = %d AND user_id = %d
            """.formatted(projectId, userId));
        String webSessionId = "s".repeat(43);
        jdbc.update("""
            INSERT INTO core_user_web_sessions (
                session_id, user_id, account_auth_version, status, expires_at
            ) VALUES (?, ?, ?, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 1 HOUR))
            """, webSessionId, userId, authVersion);
        insertWorkspace(jdbc, "a".repeat(43), webSessionId, userId, projectId, memberId, authVersion);

        migrate(url, username, password, "74");

        assertThat(requiredLong(jdbc, """
            SELECT COUNT(*) FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'collab_workspace_sessions'
              AND index_name = 'uk_collab_workspace_sid_project'
              AND non_unique = 0
            """)).isEqualTo(2);
        assertThatThrownBy(() -> insertWorkspace(
            jdbc,
            "b".repeat(43),
            webSessionId,
            userId,
            projectId,
            memberId,
            authVersion
        )).isInstanceOf(DuplicateKeyException.class);
        assertThat(jdbc.queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class)).isEqualTo("74");
    }

    private static void insertWorkspace(
        JdbcTemplate jdbc,
        String tokenHash,
        String webSessionId,
        long userId,
        long projectId,
        long memberId,
        long authVersion
    ) {
        jdbc.update("""
            INSERT INTO collab_workspace_sessions (
                token_hash, web_session_id, user_id, account_auth_version, audience,
                project_id, member_id, member_auth_version, status, expires_at
            ) VALUES (?, ?, ?, ?, 'COLLAB', ?, ?, 1, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 1 HOUR))
            """, tokenHash, webSessionId, userId, authVersion, projectId, memberId);
    }

    private static void migrate(String url, String username, String password, String target) {
        Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .target(target)
            .load()
            .migrate();
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        if (value == null) {
            throw new IllegalStateException("Required integration fixture is missing");
        }
        return value;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
