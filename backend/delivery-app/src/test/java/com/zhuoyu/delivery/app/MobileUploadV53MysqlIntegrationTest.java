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

class MobileUploadV53MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "MINIAPP_DB0_FRESH_URL", matches = ".+")
    void photoPdfAndDocumentBatchRulesRemainCompatibleAfterV103() throws Exception {
        String url = requiredEnvironment("MINIAPP_DB0_FRESH_URL");
        Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("MINIAPP_DB0_TEST_USERNAME"),
                requiredEnvironment("MINIAPP_DB0_TEST_PASSWORD")
            )
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();

        try (Connection connection = DriverManager.getConnection(
            url,
            requiredEnvironment("MINIAPP_DB0_TEST_USERNAME"),
            requiredEnvironment("MINIAPP_DB0_TEST_PASSWORD")
        )) {
            insertBatch(connection, "PHOTO", 1);
            insertBatch(connection, "PHOTO", 9);
            insertBatch(connection, "PDF", 1);
            insertBatch(connection, "DOCUMENT", 1);
            insertBatch(connection, "DOCUMENT", 9);

            assertThatThrownBy(() -> insertBatch(connection, "PHOTO", 10))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insertBatch(connection, "PDF", 2))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insertBatch(connection, "DOCUMENT", 10))
                .isInstanceOf(SQLException.class);

            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("""
                     SELECT COUNT(*)
                     FROM mobile_file_upload_batches
                     WHERE client_batch_id LIKE 'db0-v53-%'
                     """)) {
                assertThat(result.next()).isTrue();
                assertThat(result.getInt(1)).isEqualTo(5);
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
                    1, 1, 'db0-v53-%s', '%s', %d, 0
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
