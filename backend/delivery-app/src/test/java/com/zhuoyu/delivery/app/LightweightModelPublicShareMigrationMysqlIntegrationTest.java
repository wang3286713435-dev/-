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
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class LightweightModelPublicShareMigrationMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "MODEL_SHARE_FRESH_URL", matches = ".+")
    void freshV1ToV72CreatesOpaqueShareLedgerAndConstraints() throws Exception {
        String url = requiredEnvironment("MODEL_SHARE_FRESH_URL");
        migrate(url, "72");
        assertV72Schema(url);
        assertLedgerConstraints(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MODEL_SHARE_UPGRADE_URL", matches = ".+")
    void v71ToV72IsAdditiveAndPreservesExistingFiles() throws Exception {
        String url = requiredEnvironment("MODEL_SHARE_UPGRADE_URL");
        migrate(url, "71");
        long filesBefore;
        long objectVersionsBefore;
        try (Connection connection = connection(url)) {
            filesBefore = queryLong(connection, "SELECT COUNT(1) FROM data_file_resources");
            objectVersionsBefore = queryLong(connection,
                "SELECT COUNT(1) FROM data_file_object_versions");
        }

        migrate(url, "72");
        assertV72Schema(url);
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, "SELECT COUNT(1) FROM data_file_resources"))
                .isEqualTo(filesBefore);
            assertThat(queryLong(connection, "SELECT COUNT(1) FROM data_file_object_versions"))
                .isEqualTo(objectVersionsBefore);
            assertThat(queryLong(connection, """
                SELECT COUNT(1) FROM flyway_schema_history
                WHERE version = '72' AND success = 1
                """)).isEqualTo(1L);
        }
    }

    private static void assertV72Schema(String url) throws SQLException {
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                    'visualization_model_shares',
                    'visualization_model_share_sessions'
                  )
                """)).isEqualTo(2L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                    'visualization_model_shares',
                    'visualization_model_share_sessions'
                  )
                  AND LOWER(column_name) IN (
                    'bucket', 'object_key', 'storage_uri', 'nas_path', 'secret', 'session_token'
                  )
                """)).isZero();
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.table_constraints
                WHERE table_schema = DATABASE()
                  AND constraint_name IN (
                    'fk_model_share_file',
                    'fk_model_share_revision',
                    'fk_model_share_source_object',
                    'fk_model_share_session_share',
                    'chk_model_share_target_type',
                    'chk_model_share_provider'
                  )
                """)).isEqualTo(6L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM core_permissions
                WHERE code = 'VISUALIZATION_LIGHTWEIGHT_SHARE'
                  AND module_code = 'visualization'
                  AND deleted = 0
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(DISTINCT role.code)
                FROM core_roles role
                JOIN core_role_permissions grant_row
                  ON grant_row.role_id = role.id AND grant_row.deleted = 0
                JOIN core_permissions permission
                  ON permission.id = grant_row.permission_id
                 AND permission.code = 'VISUALIZATION_LIGHTWEIGHT_SHARE'
                 AND permission.deleted = 0
                WHERE role.code IN ('PROJECT_OWNER', 'BIM_LEAD', 'PROJECT_ADMIN')
                  AND role.deleted = 0
                """)).isEqualTo(3L);
        }
    }

    private static void assertLedgerConstraints(String url) throws SQLException {
        try (Connection connection = connection(url); Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                INSERT INTO data_file_resources (
                    project_id, original_name, file_kind, mime_type, size_bytes,
                    storage_uri, version_no, process_status
                ) VALUES (
                    1, 'share-fixture.glb', 'MODEL', 'model/gltf-binary', 12,
                    'object://opaque-fixture', 'V1', 'READY'
                )
                """);
            long fileId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, checksum, content_type, size_bytes,
                    storage_state, migration_status
                ) VALUES (
                    'MINIO', 'isolated-test', 'opaque-fixture', REPEAT('a', 64),
                    'model/gltf-binary', 12, 'OBJECT_STORED', 'NOT_REQUIRED'
                )
                """);
            long storageObjectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_object_versions (
                    file_id, storage_object_id, version_no, active, storage_state,
                    migration_status, checksum, content_type, size_bytes
                ) VALUES (
                    %d, %d, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
                    REPEAT('a', 64), 'model/gltf-binary', 12
                )
                """.formatted(fileId, storageObjectId));
            long objectVersionId = queryLong(connection, "SELECT LAST_INSERT_ID()");

            String insert = """
                INSERT INTO visualization_model_shares (
                    share_uuid, public_id, secret_hash, project_id, file_id, revision_id,
                    source_object_version_id, source_checksum, target_type, target_id,
                    provider, target_fingerprint, display_name, version_label,
                    status, created_by, creator_auth_version, expires_at
                ) VALUES (
                    '%s', '%s', REPEAT('b', 64), %d, %d, NULL,
                    %d, REPEAT('a', 64), 'NATIVE_ARTIFACT', 99,
                    'NATIVE_GLTF', REPEAT('c', 64), 'share-fixture.glb', 'V1',
                    'ACTIVE', 1, 1, CURRENT_TIMESTAMP + INTERVAL 7 DAY
                )
                """;
            statement.executeUpdate(insert.formatted(
                "00000000-0000-0000-0000-000000000001", "public-fixture-1", 1, fileId,
                objectVersionId));

            assertThatThrownBy(() -> statement.executeUpdate(insert.formatted(
                "00000000-0000-0000-0000-000000000002", "public-fixture-2", 1, fileId,
                objectVersionId)))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.executeUpdate(insert.formatted(
                "00000000-0000-0000-0000-000000000003", "public-fixture-3", 2, fileId,
                objectVersionId).replace("REPEAT('c', 64)", "REPEAT('d', 64)")))
                .isInstanceOf(SQLException.class);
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
        return requiredEnvironment("MODEL_SHARE_MIGRATION_TEST_USERNAME");
    }

    private static String password() {
        return requiredEnvironment("MODEL_SHARE_MIGRATION_TEST_PASSWORD");
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
