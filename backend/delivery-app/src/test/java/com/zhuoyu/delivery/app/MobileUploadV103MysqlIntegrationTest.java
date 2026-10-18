package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class MobileUploadV103MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "MINIAPP_DOCUMENT_V103_UPGRADE_URL", matches = ".+")
    void upgradesV102WithoutChangingHistoricalPhotoPdfOrSingleDocumentRows()
        throws Exception {
        String url = requiredEnvironment("MINIAPP_DOCUMENT_V103_UPGRADE_URL");
        String username = requiredEnvironment("MINIAPP_DB0_TEST_USERNAME");
        String password = requiredEnvironment("MINIAPP_DB0_TEST_PASSWORD");
        Flyway predecessor = Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .target("102")
            .cleanDisabled(true)
            .load();
        predecessor.migrate();

        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            insertBatch(connection, "PHOTO", 9);
            insertBatch(connection, "PDF", 1);
            insertBatch(connection, "DOCUMENT", 1);
            assertThatThrownBy(() -> insertBatch(connection, "DOCUMENT", 2))
                .isInstanceOf(SQLException.class);
        }

        Flyway latest = Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load();
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(latest.migrate().migrationsExecuted).isZero();

        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            insertBatch(connection, "DOCUMENT", 2);
            insertBatch(connection, "DOCUMENT", 9);
            assertThatThrownBy(() -> insertBatch(connection, "DOCUMENT", 10))
                .isInstanceOf(SQLException.class);
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("""
                     SELECT version, success
                     FROM flyway_schema_history
                     WHERE version = '103'
                     """)) {
                assertThat(result.next()).isTrue();
                assertThat(result.getBoolean("success")).isTrue();
            }
        }
    }

    private static void insertBatch(Connection connection, String kind, int expectedSize)
        throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                INSERT INTO mobile_file_upload_batches (
                    project_id, user_id, client_batch_id, kind, expected_size, reserved_count
                ) VALUES (
                    1, 1, 'v103-upgrade-%s', '%s', %d, 0
                )
                """.formatted(UUID.randomUUID(), kind, expectedSize));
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
