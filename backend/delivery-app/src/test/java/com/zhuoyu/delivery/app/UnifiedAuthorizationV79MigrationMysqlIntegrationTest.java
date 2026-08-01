package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class UnifiedAuthorizationV79MigrationMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "AUTH_RBAC_V79_FRESH_URL", matches = ".+")
    void freshV1ToV79EnforcesManagementInheritanceAndPersonalDenials() throws Exception {
        String url = requiredEnvironment("AUTH_RBAC_V79_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '79' AND success = 1
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                      'core_organization_unit_system_roles',
                      'core_user_permission_denials',
                      'core_user_project_denials'
                  )
                """)).isEqualTo(3);

            execute(connection, """
                INSERT INTO core_organization_units (code, name, status)
                VALUES ('AUTH_RBAC_V79_MANAGEMENT', '权限测试管理部门', 'ACTIVE')
                """);
            execute(connection, """
                UPDATE core_users
                SET organization_unit_id = (
                    SELECT id FROM core_organization_units
                    WHERE code = 'AUTH_RBAC_V79_MANAGEMENT'
                )
                WHERE id = 2
                """);
            execute(connection, """
                INSERT INTO core_organization_unit_system_roles (
                    organization_unit_id, system_role_id, assignment_source, deleted
                )
                SELECT organization.id, role.id, 'SUPER_ADMIN_CONFIGURATION', 0
                FROM core_organization_units organization
                JOIN core_system_roles role ON role.code = 'COMPANY_MANAGEMENT'
                WHERE organization.code = 'AUTH_RBAC_V79_MANAGEMENT'
                """);
            execute(connection, """
                INSERT INTO core_user_permission_denials (
                    user_id, permission_id, project_id, reason,
                    created_by, updated_by, deleted
                )
                SELECT 2, permission.id, 1, '隔离验证项目功能禁用', 1, 1, 0
                FROM core_permissions permission
                WHERE permission.code = 'CORE_PROJECT_SWITCH'
                """);
            execute(connection, """
                INSERT INTO core_user_project_denials (
                    user_id, project_id, reason, created_by, updated_by, deleted
                ) VALUES (2, 2, '隔离验证项目禁用', 1, 1, 0)
                """);
        }

        var dataSource = new DriverManagerDataSource(
            url,
            requiredEnvironment("AUTH_RBAC_V79_TEST_USERNAME"),
            requiredEnvironment("AUTH_RBAC_V79_TEST_PASSWORD")
        );
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var roleRepository = new SystemRoleRepository(jdbc);
        var systemRoles = new SystemRoleApplicationService(
            roleRepository,
            mock(UnifiedSessionRevocationService.class),
            mock(AuthorizationMutationLockService.class)
        );
        var authorization = new ProjectAuthorizationApplicationService(
            new PermissionRepository(jdbc),
            systemRoles
        );

        assertThat(systemRoles.isCompanyManagement(2L)).isTrue();
        assertThat(systemRoles.listSystemRoleCodes(2L)).contains("COMPANY_MANAGEMENT");
        assertThat(authorization.listEffectivePermissions(2L, 1L))
            .extracting(permission -> permission.code())
            .doesNotContain("CORE_PROJECT_SWITCH")
            .isNotEmpty();
        assertThat(authorization.listEffectivePermissions(2L, 2L)).isEmpty();
        var managementDecision = authorization.authorize(
            2L,
            1L,
            "DATA_STEWARD_FILE_READ",
            "PROJECT"
        );
        assertThat(managementDecision.allowed()).isTrue();
        assertThat(managementDecision.sourceSummary()).containsExactly("COMPANY_MANAGEMENT");
        assertThat(managementDecision.authVersion()).isPositive();
        assertThat(authorization.listAllowedUserIds(
            1L,
            List.of(1L, 2L),
            "DATA_STEWARD_FILE_READ",
            "PROJECT"
        )).containsExactly(1L, 2L);
        assertThat(authorization.listAllowedUserIds(
            1L,
            List.of(1L, 2L),
            "CORE_PROJECT_SWITCH",
            "PROJECT"
        )).containsExactly(1L);
        assertThat(authorization.listAllowedUserIds(
            2L,
            List.of(1L, 2L),
            "DATA_STEWARD_FILE_READ",
            "PROJECT"
        )).containsExactly(1L);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AUTH_RBAC_V79_UPGRADE_URL", matches = ".+")
    void v78ToV79PreservesExistingProjectRoleLedger() throws Exception {
        String url = requiredEnvironment("AUTH_RBAC_V79_UPGRADE_URL");
        migrate(url, "78");

        List<String> before;
        try (Connection connection = connection(url)) {
            before = projectRoleSnapshot(connection);
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(projectRoleSnapshot(connection)).isEqualTo(before);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '79' AND success = 1
                """)).isEqualTo(1);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM core_system_roles
                WHERE code = 'COMPANY_MANAGEMENT' AND deleted = 0
                """)).isEqualTo(1);
        }
    }

    private static List<String> projectRoleSnapshot(Connection connection) throws SQLException {
        List<String> snapshot = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("""
                 SELECT id, user_id, project_id, role_id, grant_source, deleted
                 FROM core_user_project_roles
                 ORDER BY id
                 """)) {
            while (resultSet.next()) {
                snapshot.add(String.join("|",
                    String.valueOf(resultSet.getLong("id")),
                    String.valueOf(resultSet.getLong("user_id")),
                    String.valueOf(resultSet.getLong("project_id")),
                    String.valueOf(resultSet.getLong("role_id")),
                    resultSet.getString("grant_source"),
                    String.valueOf(resultSet.getInt("deleted"))
                ));
            }
        }
        return snapshot;
    }

    private static void migrate(String url, String target) {
        var configuration = Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("AUTH_RBAC_V79_TEST_USERNAME"),
                requiredEnvironment("AUTH_RBAC_V79_TEST_PASSWORD")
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
            requiredEnvironment("AUTH_RBAC_V79_TEST_USERNAME"),
            requiredEnvironment("AUTH_RBAC_V79_TEST_PASSWORD")
        );
    }

    private static int queryInt(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
