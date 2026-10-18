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

class FileDeliveryV91MigrationMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_FRESH_URL", matches = ".+")
    void freshV1ToV91CreatesConstrainedProviderNeutralLedger() throws Exception {
        String url = required("FILE_DELIVERY_V91_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                    'data_file_delivery_cache_control',
                    'data_file_delivery_cache_entries',
                    'data_file_delivery_cache_attempts',
                    'data_file_delivery_cache_parts',
                    'data_file_share_grants',
                    'data_file_share_code_attempts',
                    'data_file_share_access_sessions',
                    'data_file_share_download_sessions',
                    'data_file_delivery_usage_daily'
                  )
                """)).isEqualTo(9L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND (
                      table_name LIKE 'data_file_delivery%'
                      OR table_name LIKE 'data_file_share%'
                  )
                  AND LOWER(column_name) IN (
                    'bucket', 'object_key', 'nas_path', 'storage_uri',
                    'signed_url', 'secret_id', 'secret_key', 'plaintext_code'
                  )
                """)).isZero();
            createSourceFixture(connection);
            assertCacheAndShareConstraints(connection);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_UPGRADE_URL", matches = ".+")
    void v90ToV91IsAdditiveAndPreservesCanonicalLedgers() throws Exception {
        String url = required("FILE_DELIVERY_V91_UPGRADE_URL");
        migrate(url, "90");
        long filesBefore;
        long objectsBefore;
        try (Connection connection = connection(url)) {
            filesBefore = queryLong(connection, "SELECT COUNT(*) FROM data_file_resources");
            objectsBefore = queryLong(connection, "SELECT COUNT(*) FROM data_storage_objects");
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, "SELECT COUNT(*) FROM data_file_resources"))
                .isEqualTo(filesBefore);
            assertThat(queryLong(connection, "SELECT COUNT(*) FROM data_storage_objects"))
                .isEqualTo(objectsBefore);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM flyway_schema_history
                WHERE version = '91' AND success = 1
                """)).isEqualTo(1L);
        }
    }

    private static void createSourceFixture(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                INSERT INTO data_file_resources (
                    project_id, original_name, file_kind, mime_type, size_bytes,
                    storage_uri, version_no, process_status
                ) VALUES (
                    1, 'delivery-fixture.pdf', 'DOCUMENT', 'application/pdf', 4096,
                    'object://isolated-fixture', 'V1', 'READY'
                )
                """);
            long fileId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, checksum, content_type, size_bytes,
                    storage_state, migration_status
                ) VALUES (
                    'MINIO', 'isolated', 'source-fixture', REPEAT('a', 64),
                    'application/pdf', 4096, 'OBJECT_STORED', 'NOT_REQUIRED'
                )
                """);
            long storageObjectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_object_versions (
                    file_id, storage_object_id, version_no, active, storage_state,
                    migration_status, checksum, content_type, size_bytes
                ) VALUES (
                    %d, %d, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
                    REPEAT('a', 64), 'application/pdf', 4096
                )
                """.formatted(fileId, storageObjectId));
            long objectVersionId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_revisions (
                    project_id, file_id, revision_no, version_label,
                    source_upload_session_id, original_name, mime_type, size_bytes,
                    checksum, status, uploaded_by
                ) VALUES (
                    1, %d, 1, 'V1', 'file-delivery-v91-fixture',
                    'delivery-fixture.pdf', 'application/pdf', 4096,
                    REPEAT('a', 64), 'READY', 1
                )
                """.formatted(fileId));
            long revisionId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_revision_objects (
                    project_id, file_id, revision_id, object_version_id,
                    binding_type, current_read, created_by
                ) VALUES (1, %d, %d, %d, 'UPLOAD_SOURCE', 1, 1)
                """.formatted(fileId, revisionId, objectVersionId));
            long revisionObjectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_delivery_cache_entries (
                    cache_uuid, project_id, file_id, revision_id,
                    source_revision_object_id, source_object_version_id,
                    source_checksum, source_size_bytes, source_mime_type,
                    requested_by, state
                ) VALUES (
                    '00000000-0000-0000-0000-000000000091', 1, %d, %d,
                    %d, %d, REPEAT('a', 64), 4096, 'application/pdf', 1, 'QUEUED'
                )
                """.formatted(fileId, revisionId, revisionObjectId, objectVersionId));
        }
    }

    private static void assertCacheAndShareConstraints(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            long cacheId = queryLong(connection,
                "SELECT id FROM data_file_delivery_cache_entries LIMIT 1");
            long fileId = queryLong(connection,
                "SELECT file_id FROM data_file_delivery_cache_entries WHERE id = " + cacheId);
            long revisionId = queryLong(connection,
                "SELECT revision_id FROM data_file_delivery_cache_entries WHERE id = " + cacheId);
            String duplicateCache = """
                INSERT INTO data_file_delivery_cache_entries (
                    cache_uuid, project_id, file_id, revision_id,
                    source_revision_object_id, source_object_version_id,
                    source_checksum, source_size_bytes, requested_by, state
                ) SELECT '00000000-0000-0000-0000-000000000092', project_id, file_id,
                         revision_id, source_revision_object_id, source_object_version_id,
                         source_checksum, source_size_bytes, requested_by, 'QUEUED'
                  FROM data_file_delivery_cache_entries WHERE id = %d
                """.formatted(cacheId);
            assertThatThrownBy(() -> statement.executeUpdate(duplicateCache))
                .isInstanceOf(SQLException.class);

            statement.executeUpdate("""
                INSERT INTO data_file_delivery_cache_attempts (
                    cache_entry_id, attempt_no, state
                ) VALUES (%d, 1, 'PENDING')
                """.formatted(cacheId));
            assertThatThrownBy(() -> statement.executeUpdate("""
                INSERT INTO data_file_delivery_cache_attempts (
                    cache_entry_id, attempt_no, state
                ) VALUES (%d, 2, 'PENDING')
                """.formatted(cacheId))).isInstanceOf(SQLException.class);
            statement.executeUpdate("""
                UPDATE data_file_delivery_cache_attempts
                SET state = 'SUCCEEDED', completed_at = CURRENT_TIMESTAMP
                WHERE cache_entry_id = %d AND attempt_no = 1
                """.formatted(cacheId));
            statement.executeUpdate("""
                INSERT INTO data_file_delivery_cache_attempts (
                    cache_entry_id, attempt_no, state
                ) VALUES (%d, 2, 'PENDING')
                """.formatted(cacheId));

            statement.executeUpdate("""
                INSERT INTO data_file_share_grants (
                    share_uuid, public_token_digest, extract_code_digest,
                    cache_entry_id, project_id, file_id, revision_id, source_checksum,
                    opaque_file_id, opaque_revision_id, created_by, source_client,
                    file_name, size_bytes, mime_type,
                    expires_at, max_downloads, used_downloads, state
                ) VALUES (
                    '00000000-0000-0000-0000-000000000191', REPEAT('b', 64),
                    REPEAT('c', 64), %d, 1, %d, %d, REPEAT('a', 64),
                    'of_test_file', 'of_test_revision', 1, 'MOBILE',
                    'delivery-fixture.pdf', 4096, 'application/pdf',
                    CURRENT_TIMESTAMP + INTERVAL 3 DAY, 1, 0, 'ACTIVE'
                )
                """.formatted(cacheId, fileId, revisionId));
            long shareId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            assertThatThrownBy(() -> statement.executeUpdate("""
                UPDATE data_file_share_grants SET used_downloads = 2 WHERE id = %d
                """.formatted(shareId))).isInstanceOf(SQLException.class);

            statement.executeUpdate("""
                INSERT INTO data_file_share_code_attempts (
                    share_grant_id, recipient_fingerprint_digest,
                    failed_attempts, blocked_until
                ) VALUES (%d, REPEAT('9', 64), 5,
                    CURRENT_TIMESTAMP + INTERVAL 10 MINUTE)
                """.formatted(shareId));
            assertThatThrownBy(() -> statement.executeUpdate("""
                INSERT INTO data_file_share_code_attempts (
                    share_grant_id, recipient_fingerprint_digest, failed_attempts
                ) VALUES (%d, REPEAT('9', 64), 1)
                """.formatted(shareId))).isInstanceOf(SQLException.class);

            statement.executeUpdate("""
                INSERT INTO data_file_share_access_sessions (
                    share_grant_id, session_digest, recipient_fingerprint_digest,
                    expires_at, state
                ) VALUES (%d, REPEAT('d', 64), REPEAT('e', 64),
                    CURRENT_TIMESTAMP + INTERVAL 10 MINUTE, 'VERIFIED')
                """.formatted(shareId));
            long accessId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            String insertDownload = """
                INSERT INTO data_file_share_download_sessions (
                    share_grant_id, access_session_id, download_session_digest,
                    count_key_digest, expires_at, state
                ) VALUES (%d, %d, '%s', REPEAT('f', 64),
                    CURRENT_TIMESTAMP + INTERVAL 5 MINUTE, 'ACTIVE')
                """;
            statement.executeUpdate(insertDownload.formatted(
                shareId, accessId, "1".repeat(64)));
            assertThatThrownBy(() -> statement.executeUpdate(insertDownload.formatted(
                shareId, accessId, "2".repeat(64))))
                .isInstanceOf(SQLException.class);
        }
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
        return required("FILE_DELIVERY_V91_USERNAME");
    }

    private static String password() {
        return required("FILE_DELIVERY_V91_PASSWORD");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
