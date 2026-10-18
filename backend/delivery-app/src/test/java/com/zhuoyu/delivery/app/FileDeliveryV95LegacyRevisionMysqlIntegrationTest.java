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
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class FileDeliveryV95LegacyRevisionMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V95_FRESH_URL", matches = ".+")
    void freshV1ToV95IsValid() throws Exception {
        String url = required("FILE_DELIVERY_V95_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertLatestV95(connection);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V95_UPGRADE_URL", matches = ".+")
    void v94ToV95BackfillsOnlyUniquelyProvenReadableObjects() throws Exception {
        String url = required("FILE_DELIVERY_V95_UPGRADE_URL");
        migrate(url, "94");

        long eligibleFile;
        long unverifiedFile;
        try (Connection connection = connection(url)) {
            eligibleFile = insertObjectifiedFile(connection, "eligible.pdf", true, 'a');
            unverifiedFile = insertObjectifiedFile(connection, "unverified.pdf", false, 'b');
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertLatestV95(connection);
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                  FROM data_file_revisions revision
                  JOIN data_file_revision_objects binding
                    ON binding.revision_id = revision.id
                   AND binding.current_read = 1
                   AND binding.retired_at IS NULL
                  JOIN data_file_resources file
                    ON file.current_revision_id = revision.id
                 WHERE revision.file_id = %d
                   AND revision.status = 'READY'
                   AND binding.binding_type = 'OBJECTIFICATION_PROVEN'
                """.formatted(eligibleFile))).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_revisions WHERE file_id = %d
                """.formatted(unverifiedFile))).isZero();
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_resources
                 WHERE id = %d AND current_revision_id IS NULL
                """.formatted(unverifiedFile))).isEqualTo(1L);

            long revisionCount = queryLong(connection, "SELECT COUNT(*) FROM data_file_revisions");
            long bindingCount = queryLong(
                connection,
                "SELECT COUNT(*) FROM data_file_revision_objects"
            );
            ScriptUtils.executeSqlScript(
                connection,
                new ClassPathResource(
                    "db/migration/V95__objectified_file_revision_closure.sql"
                )
            );
            assertThat(queryLong(connection, "SELECT COUNT(*) FROM data_file_revisions"))
                .isEqualTo(revisionCount);
            assertThat(queryLong(connection, "SELECT COUNT(*) FROM data_file_revision_objects"))
                .isEqualTo(bindingCount);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "FILE_DELIVERY_V95_FORMAL_STRUCTURE_URL",
        matches = ".+"
    )
    void formalV94StructureSnapshotUpgradesToV95WithoutBusinessRows() throws Exception {
        String url = required("FILE_DELIVERY_V95_FORMAL_STRUCTURE_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertLatestV95(connection);
            assertThat(queryLong(connection, "SELECT COUNT(*) FROM data_file_resources"))
                .isZero();
            assertThat(queryLong(connection, "SELECT COUNT(*) FROM data_storage_objects"))
                .isZero();
        }
    }

    private static long insertObjectifiedFile(
        Connection connection,
        String name,
        boolean verified,
        char checksumCharacter
    ) throws SQLException {
        String checksum = String.valueOf(checksumCharacter).repeat(64);
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                INSERT INTO data_file_resources (
                    project_id, asset_uuid, original_name, file_kind, mime_type,
                    size_bytes, storage_uri, version_no, process_status,
                    created_by, updated_by
                ) VALUES (
                    1, UUID(), '%s', 'DOCUMENT', 'application/pdf', 4096,
                    CONCAT('object://isolated-v95-fixture/', UUID()),
                    'V1', 'READY', 1, 1
                )
                """.formatted(name));
            long fileId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, checksum, content_type, size_bytes,
                    storage_state, migration_status, last_verified_at,
                    created_by, updated_by
                ) VALUES (
                    'MINIO', 'isolated', CONCAT('v95-', UUID()), '%s',
                    'application/pdf', 4096, 'OBJECT_STORED', 'NOT_REQUIRED',
                    %s, 1, 1
                )
                """.formatted(checksum, verified ? "CURRENT_TIMESTAMP" : "NULL"));
            long storageObjectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_object_versions (
                    file_id, storage_object_id, version_no, active, storage_state,
                    migration_status, checksum, content_type, size_bytes,
                    last_verified_at, created_by, updated_by
                ) VALUES (
                    %d, %d, 'V1', 1, 'OBJECT_STORED', 'COMPLETED', '%s',
                    'application/pdf', 4096, %s, 1, 1
                )
                """.formatted(
                    fileId,
                    storageObjectId,
                    checksum,
                    verified ? "CURRENT_TIMESTAMP" : "NULL"
                ));
            return fileId;
        }
    }

    private static void assertLatestV95(Connection connection) throws SQLException {
        assertThat(queryLong(connection, """
            SELECT COUNT(*) FROM flyway_schema_history
             WHERE version = '95' AND success = 1
            """)).isEqualTo(1L);
        assertThat(queryLong(connection, """
            SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0
            """)).isZero();
    }

    private static void migrate(String url, String target) {
        var configuration = Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(url, username(), password());
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new SQLException("query returned no rows");
            }
            return result.getLong(1);
        }
    }

    private static String username() {
        return required("FILE_DELIVERY_V95_USERNAME");
    }

    private static String password() {
        return required("FILE_DELIVERY_V95_PASSWORD");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
