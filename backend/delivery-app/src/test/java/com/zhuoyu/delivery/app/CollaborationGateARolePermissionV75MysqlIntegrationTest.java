package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CollaborationGateARolePermissionV75MysqlIntegrationTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V75__collaboration_gate_a_role_permissions.sql"
    );

    @Test
    @EnabledIfEnvironmentVariable(named = "COLLAB_GATE_A_RBAC_TEST_URL", matches = ".+")
    void v74UpgradeGrantsTheMinimumProjectScopeToEveryActiveTemplateIdempotently() throws Exception {
        String url = requiredEnvironment("COLLAB_GATE_A_RBAC_TEST_URL");
        String username = requiredEnvironment("COLLAB_GATE_A_RBAC_TEST_USERNAME");
        String password = requiredEnvironment("COLLAB_GATE_A_RBAC_TEST_PASSWORD");
        migrate(url, username, password, "74");
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, username, password));

        seedRoleTemplates(jdbc);
        long activeRoleId = requiredLong(jdbc, """
            SELECT id FROM core_roles WHERE code = 'GATE_A_ACTIVE_TEST'
            """);
        long disabledRoleId = requiredLong(jdbc, """
            SELECT id FROM core_roles WHERE code = 'GATE_A_DISABLED_TEST'
            """);
        long enterPermissionId = requiredLong(jdbc, """
            SELECT id FROM core_permissions WHERE code = 'COLLAB:ENTER:PROJECT'
            """);
        jdbc.update("""
            INSERT INTO core_role_permissions (
                role_id, permission_id, data_scope, deleted
            ) VALUES (?, ?, 'SELF', 1)
            ON DUPLICATE KEY UPDATE data_scope = 'SELF', deleted = 1
            """, activeRoleId, enterPermissionId);
        jdbc.update("DELETE FROM core_role_permissions WHERE role_id = ?", disabledRoleId);

        int userProjectAssignmentsBefore = requiredInt(jdbc,
            "SELECT COUNT(*) FROM core_user_project_roles");
        migrate(url, username, password, "75");

        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_roles role
            JOIN core_permissions permission
              ON permission.code IN ('COLLAB:ENTER:PROJECT', 'TEAM:VIEW:PROJECT')
             AND permission.deleted = 0
            LEFT JOIN core_role_permissions assignment
              ON assignment.role_id = role.id
             AND assignment.permission_id = permission.id
             AND assignment.deleted = 0
             AND assignment.data_scope = 'PROJECT'
            WHERE role.template_status = 'ACTIVE'
              AND role.deleted = 0
              AND assignment.id IS NULL
            """)).isZero();
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_role_permissions assignment
            JOIN core_permissions permission ON permission.id = assignment.permission_id
            WHERE assignment.role_id = ?
              AND permission.code IN ('COLLAB:ENTER:PROJECT', 'TEAM:VIEW:PROJECT')
              AND assignment.data_scope = 'PROJECT'
              AND assignment.deleted = 0
            """, activeRoleId)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_role_permissions assignment
            JOIN core_permissions permission ON permission.id = assignment.permission_id
            WHERE assignment.role_id = ?
              AND permission.code IN ('COLLAB:ENTER:PROJECT', 'TEAM:VIEW:PROJECT')
              AND assignment.deleted = 0
            """, disabledRoleId)).isZero();
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_role_permissions assignment
            JOIN core_permissions permission ON permission.id = assignment.permission_id
            WHERE assignment.role_id = ?
              AND permission.code IN ('TEAM:MANAGE:PROJECT', 'COLLAB_AUDIT:VIEW:PROJECT')
              AND assignment.deleted = 0
            """, activeRoleId)).isZero();
        assertThat(requiredInt(jdbc,
            "SELECT COUNT(*) FROM core_user_project_roles"))
            .isEqualTo(userProjectAssignmentsBefore);
        assertThat(jdbc.queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class)).isEqualTo("75");

        int assignmentsAfterMigration = requiredInt(jdbc,
            "SELECT COUNT(*) FROM core_role_permissions");
        String migrationSql = Files.readString(MIGRATION);
        jdbc.execute(migrationSql);
        jdbc.execute(migrationSql);
        assertThat(requiredInt(jdbc,
            "SELECT COUNT(*) FROM core_role_permissions"))
            .isEqualTo(assignmentsAfterMigration);
    }

    private static void seedRoleTemplates(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO core_roles (
                code, name, description, template_type, template_status,
                is_protected, sort_order, deleted
            ) VALUES
                ('GATE_A_ACTIVE_TEST', 'Gate A active test', '', 'CUSTOM', 'ACTIVE', 0, 900, 0),
                ('GATE_A_DISABLED_TEST', 'Gate A disabled test', '', 'CUSTOM', 'DISABLED', 0, 901, 0)
            ON DUPLICATE KEY UPDATE
                template_type = VALUES(template_type),
                template_status = VALUES(template_status),
                deleted = 0
            """);
    }

    private static void migrate(
        String url,
        String username,
        String password,
        String target
    ) {
        var configuration = Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        if (value == null) {
            throw new IllegalStateException("Required integration fixture is missing");
        }
        return value;
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
