package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class M3y5cMigrationMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "M3Y5C_FRESH_URL", matches = ".+")
    void freshV1ToV71CreatesTheObjectPrimaryFileManagerConstraints() throws Exception {
        String url = requiredEnvironment("M3Y5C_FRESH_URL");
        migrate(url, "71");
        assertV71Schema(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "M3Y5C_UPGRADE_URL", matches = ".+")
    void v70ToV71UpgradeIsAdditiveAndPreservesExistingRows() throws Exception {
        String url = requiredEnvironment("M3Y5C_UPGRADE_URL");
        migrate(url, "70");
        long filesBefore;
        long workspacesBefore;
        try (Connection connection = connection(url)) {
            filesBefore = queryLong(connection, "SELECT COUNT(1) FROM data_file_resources");
            workspacesBefore = queryLong(connection,
                "SELECT COUNT(1) FROM data_project_storage_workspaces");
        }

        migrate(url, "71");
        assertV71Schema(url);
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, "SELECT COUNT(1) FROM data_file_resources"))
                .isEqualTo(filesBefore);
            assertThat(queryLong(connection,
                "SELECT COUNT(1) FROM data_project_storage_workspaces"))
                .isEqualTo(workspacesBefore);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM flyway_schema_history
                WHERE version = '71' AND success = 1
                """)).isEqualTo(1L);
        }
    }

    private static void assertV71Schema(String url) throws SQLException {
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND (
                    (table_name = 'data_file_resources' AND column_name = 'row_version')
                    OR (table_name = 'data_project_storage_workspaces' AND column_name IN (
                      'cutover_generation', 'legacy_readonly_enabled', 'cutover_at', 'row_version'
                    ))
                    OR (table_name = 'data_file_access_tickets' AND column_name IN (
                      'source_binding_id', 'source_binding_row_version',
                      'source_snapshot_size_bytes', 'source_snapshot_mtime_millis'
                    ))
                  )
                """)).isEqualTo(9L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name = 'data_file_copy_origins'
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.table_constraints
                WHERE table_schema = DATABASE()
                  AND constraint_name IN (
                    'chk_access_ticket_read_policy',
                    'chk_access_ticket_read_binding',
                    'fk_access_ticket_source_binding_scope',
                    'fk_file_copy_source_object_version'
                  )
                """)).isEqualTo(4L);
        }
    }

    private static void migrate(String url, String target) {
        Flyway.configure()
            .dataSource(dataSource(url))
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(url, username(), password());
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(url, username(), password());
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            if (!resultSet.next()) {
                throw new SQLException("Query returned no rows");
            }
            return resultSet.getLong(1);
        }
    }

    private static String username() {
        return requiredEnvironment("M3Y5C_MIGRATION_TEST_USERNAME");
    }

    private static String password() {
        return requiredEnvironment("M3Y5C_MIGRATION_TEST_PASSWORD");
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
