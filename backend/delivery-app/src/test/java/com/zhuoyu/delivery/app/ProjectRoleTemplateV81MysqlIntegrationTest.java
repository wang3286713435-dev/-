package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class ProjectRoleTemplateV81MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "AUTH_RBAC_V79_FRESH_URL", matches = ".+")
    void freshV1ToV81InitializesPositiveRoleTemplateVersions() throws Exception {
        String url = requiredEnvironment("AUTH_RBAC_V79_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT MIN(row_version)
                FROM core_roles
                WHERE deleted = 0
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '81' AND success = 1
                """)).isEqualTo(1L);
        }

        assertThatThrownBy(() -> {
            try (Connection connection = connection(url)) {
                execute(connection, """
                    UPDATE core_roles
                    SET row_version = 0
                    WHERE code = 'PROJECT_OWNER'
                    """);
            }
        }).isInstanceOf(SQLException.class);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AUTH_RBAC_V81_UPGRADE_URL", matches = ".+")
    void v80ToV81PreservesExistingTemplatesAndInitializesTheirVersions() throws Exception {
        String url = requiredEnvironment("AUTH_RBAC_V81_UPGRADE_URL");
        migrate(url, "80");
        long roleCount;
        try (Connection connection = connection(url)) {
            roleCount = queryLong(connection, "SELECT COUNT(*) FROM core_roles");
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, "SELECT COUNT(*) FROM core_roles"))
                .isEqualTo(roleCount);
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM core_roles
                WHERE row_version = 1
                """)).isEqualTo(roleCount);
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
