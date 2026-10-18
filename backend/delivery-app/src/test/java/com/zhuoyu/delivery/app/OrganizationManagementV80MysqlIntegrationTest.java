package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.core.organization.repository.OrganizationAuthorizationRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class OrganizationManagementV80MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "AUTH_RBAC_V79_FRESH_URL", matches = ".+")
    void freshV1ToV80EnforcesMonotonicOrganizationRoleVersions() throws Exception {
        String url = requiredEnvironment("AUTH_RBAC_V79_FRESH_URL");
        migrate(url, null);
        long organizationUnitId;
        try (Connection connection = connection(url)) {
            execute(connection, """
                INSERT INTO core_organization_units (code, name, status)
                VALUES ('AUTH_RBAC_V80_CONCURRENCY', '权限并发测试部门', 'ACTIVE')
                """);
            organizationUnitId = queryLong(connection, """
                SELECT id FROM core_organization_units
                WHERE code = 'AUTH_RBAC_V80_CONCURRENCY'
                """);
        }

        var dataSource = new DriverManagerDataSource(
            url,
            requiredEnvironment("AUTH_RBAC_V79_TEST_USERNAME"),
            requiredEnvironment("AUTH_RBAC_V79_TEST_PASSWORD")
        );
        var repository = new OrganizationAuthorizationRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );

        assertThat(repository.findOrganizationUnit(organizationUnitId).orElseThrow())
            .extracting("managementDepartment", "rowVersion")
            .containsExactly(false, 0L);
        assertThat(repository.setCompanyManagementRole(
            organizationUnitId,
            true,
            0L,
            1L
        )).isTrue();
        assertThat(repository.findOrganizationUnit(organizationUnitId).orElseThrow())
            .extracting("managementDepartment", "rowVersion")
            .containsExactly(true, 1L);
        assertThat(repository.setCompanyManagementRole(
            organizationUnitId,
            false,
            1L,
            1L
        )).isTrue();
        assertThat(repository.setCompanyManagementRole(
            organizationUnitId,
            true,
            1L,
            1L
        )).isFalse();
        assertThat(repository.setCompanyManagementRole(
            organizationUnitId,
            true,
            2L,
            1L
        )).isTrue();
        assertThat(repository.findOrganizationUnit(organizationUnitId).orElseThrow())
            .extracting("managementDepartment", "rowVersion")
            .containsExactly(true, 3L);

        assertThatThrownBy(() -> {
            try (Connection connection = connection(url)) {
                execute(connection, """
                    UPDATE core_organization_unit_system_roles
                    SET row_version = 0
                    WHERE organization_unit_id = %d
                    """.formatted(organizationUnitId));
            }
        }).isInstanceOf(SQLException.class);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AUTH_RBAC_V80_UPGRADE_URL", matches = ".+")
    void v79ToV80PreservesExistingDepartmentRoleBindings() throws Exception {
        String url = requiredEnvironment("AUTH_RBAC_V80_UPGRADE_URL");
        migrate(url, "79");
        try (Connection connection = connection(url)) {
            execute(connection, """
                INSERT INTO core_organization_units (code, name, status)
                VALUES ('AUTH_RBAC_V80_UPGRADE', '权限升级测试部门', 'ACTIVE')
                """);
            execute(connection, """
                INSERT INTO core_organization_unit_system_roles (
                    organization_unit_id, system_role_id, assignment_source, deleted
                )
                SELECT organization.id, role.id, 'SUPER_ADMIN_CONFIGURATION', 0
                FROM core_organization_units organization
                JOIN core_system_roles role ON role.code = 'COMPANY_MANAGEMENT'
                WHERE organization.code = 'AUTH_RBAC_V80_UPGRADE'
                """);
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT assignment.row_version
                FROM core_organization_unit_system_roles assignment
                JOIN core_organization_units organization
                  ON organization.id = assignment.organization_unit_id
                WHERE organization.code = 'AUTH_RBAC_V80_UPGRADE'
                  AND assignment.deleted = 0
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '80' AND success = 1
                """)).isEqualTo(1L);
        }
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

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getLong(1);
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
