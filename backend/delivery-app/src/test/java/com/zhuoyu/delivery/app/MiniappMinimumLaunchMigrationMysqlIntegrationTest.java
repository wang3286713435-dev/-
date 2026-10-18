package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class MiniappMinimumLaunchMigrationMysqlIntegrationTest {

    private static final Path MIGRATION_DIR = Path.of("src/main/resources/db/migration");
    private static final Path V59 = MIGRATION_DIR.resolve(
        "V59__miniapp_minimum_launch_hardening.sql"
    );

    @Test
    void v59IsTheSingleHardeningMigrationAndDeclaresEveryRequiredGuard() throws Exception {
        assertThat(V59).exists();
        String sql = Files.readString(V59);

        assertThat(sql)
            .contains("kind IN ('PHOTO', 'PDF', 'DOCUMENT')")
            .contains("kind IN ('PDF', 'DOCUMENT') AND expected_size = 1")
            .contains("content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("attempt_count INT UNSIGNED NOT NULL DEFAULT 1")
            .contains("content_sha256 REGEXP '^[0-9a-f]{64}$'")
            .contains("read_policy VARCHAR(32) NOT NULL DEFAULT 'STANDARD'")
            .contains("source_object_version_id BIGINT NULL")
            .contains("FOREIGN KEY (project_id, file_id)")
            .contains("FOREIGN KEY (file_id, source_object_version_id)")
            .contains("read_policy IN ('STANDARD', 'MOBILE_MINIO_ONLY')")
            .contains("DATA_STEWARD_FIELD_UPLOAD")
            .contains("VISUALIZATION_LIGHTWEIGHT_REQUEST");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MINIAPP_DB0_FRESH_URL", matches = ".+")
    void freshV1ToV59EnforcesSchemaPermissionsAndCrossScopeReferences() throws Exception {
        String url = requiredEnvironment("MINIAPP_DB0_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '59' AND success = 1
                """)).isEqualTo(1);

            String batches = showCreateTable(connection, "mobile_file_upload_batches");
            assertThat(batches)
                .contains("document")
                .contains("expected_size` between 1 and 9")
                .contains("expected_size` = 1");

            String requests = showCreateTable(connection, "mobile_file_upload_requests");
            assertThat(requests)
                .contains("content_sha256` char(64)")
                .contains("collate ascii_bin")
                .contains("attempt_count` int unsigned not null default '1'")
                .contains("[0-9a-f]{64}");

            String tickets = showCreateTable(connection, "data_file_access_tickets");
            assertThat(tickets)
                .contains("read_policy` varchar(32)")
                .contains("not null default 'standard'")
                .contains("idx_access_ticket_file_source_version")
                .contains("fk_access_ticket_project_file")
                .contains("fk_access_ticket_source_object_version")
                .contains("mobile_minio_only");

            assertPermissionRoles(
                connection,
                "DATA_STEWARD_FIELD_UPLOAD",
                "DELIVERY_ENGINEER,PROJECT_ADMIN,PROJECT_VIEWER"
            );
            assertPermissionRoles(
                connection,
                "VISUALIZATION_LIGHTWEIGHT_REQUEST",
                "PROJECT_ADMIN"
            );

            long photoBatch = insertBatch(connection, "PHOTO", 1);
            insertBatch(connection, "PHOTO", 9);
            long pdfBatch = insertBatch(connection, "PDF", 1);
            insertBatch(connection, "DOCUMENT", 1);
            assertSqlRejected(connection, """
                INSERT INTO mobile_file_upload_batches (
                    project_id, user_id, client_batch_id, kind, expected_size, reserved_count
                ) VALUES (1, 1, '%s', 'DOCUMENT', 2, 0)
                """.formatted(unique("invalid-document")));
            assertSqlRejected(connection, """
                INSERT INTO mobile_file_upload_batches (
                    project_id, user_id, client_batch_id, kind, expected_size, reserved_count
                ) VALUES (1, 1, '%s', 'PHOTO', 10, 0)
                """.formatted(unique("invalid-photo")));

            execute(connection, """
                INSERT INTO mobile_file_upload_requests (
                    project_id, user_id, idempotency_key, batch_id, batch_index, state,
                    original_name, safe_name, detected_content_type, size_bytes, content_sha256
                ) VALUES (
                    1, 1, '%s', %d, 0, 'UPLOADING',
                    'document.pdf', 'document.pdf', 'application/pdf', 128, '%s'
                )
                """.formatted(unique("upload"), pdfBatch, "a".repeat(64)));
            assertThat(queryInt(connection, """
                SELECT attempt_count
                FROM mobile_file_upload_requests
                WHERE batch_id = %d
                """.formatted(pdfBatch))).isEqualTo(1);
            assertSqlRejected(connection, """
                INSERT INTO mobile_file_upload_requests (
                    project_id, user_id, idempotency_key, batch_id, batch_index, state,
                    original_name, safe_name, detected_content_type, size_bytes, content_sha256
                ) VALUES (
                    1, 1, '%s', %d, 0, 'UPLOADING',
                    'bad.jpg', 'bad.jpg', 'image/jpeg', 128, '%s'
                )
                """.formatted(unique("bad-digest"), photoBatch, "A".repeat(64)));

            Fixture fixture = insertObjectFixture(connection);
            insertTicket(connection, fixture.projectOneFile(), null, "STANDARD");
            insertTicket(
                connection,
                fixture.projectOneFile(),
                fixture.projectOneVersion(),
                "MOBILE_MINIO_ONLY"
            );

            assertSqlRejected(connection, ticketSql(
                fixture.projectOneFile(), null, "UNKNOWN"
            ));
            assertSqlRejected(connection, ticketSql(
                fixture.projectOneFile(), fixture.projectOneVersion(), "STANDARD"
            ));
            assertSqlRejected(connection, ticketSql(
                fixture.projectOneFile(), null, "MOBILE_MINIO_ONLY"
            ));
            assertSqlRejected(connection, ticketSql(
                fixture.projectOneFile(), 9_999_999_999L, "MOBILE_MINIO_ONLY"
            ));
            assertSqlRejected(connection, ticketSql(
                fixture.projectTwoFile(), fixture.projectOneVersion(), "MOBILE_MINIO_ONLY"
            ));
            assertSqlRejected(connection, ticketSqlForProject(
                2L, fixture.projectOneFile(), null, "STANDARD"
            ));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MINIAPP_DB0_UPGRADE_URL", matches = ".+")
    void v58ToV59PreservesHistoricalPhotoPdfUploadsAndStandardTicket() throws Exception {
        String url = requiredEnvironment("MINIAPP_DB0_UPGRADE_URL");
        migrate(url, "58");

        long photoBatch;
        long pdfBatch;
        long ticketId;
        try (Connection connection = connection(url)) {
            photoBatch = insertBatch(connection, "PHOTO", 2);
            pdfBatch = insertBatch(connection, "PDF", 1);
            execute(connection, """
                INSERT INTO mobile_file_upload_requests (
                    project_id, user_id, idempotency_key, batch_id, batch_index, state,
                    original_name, safe_name, detected_content_type, size_bytes
                ) VALUES (
                    1, 1, '%s', %d, 0, 'UPLOADING',
                    'history.pdf', 'history.pdf', 'application/pdf', 256
                )
                """.formatted(unique("history-upload"), pdfBatch));
            long fileId = insertFile(connection, 1L, "history.pdf");
            execute(connection, """
                INSERT INTO data_file_access_tickets (
                    ticket, file_id, project_id, user_id, action, status, expires_at
                ) VALUES ('%s', %d, 1, 1, 'PREVIEW', 'ACTIVE', DATE_ADD(NOW(), INTERVAL 5 MINUTE))
                """.formatted(unique("history-ticket"), fileId));
            ticketId = queryLong(connection, "SELECT LAST_INSERT_ID()");
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM mobile_file_upload_batches
                WHERE id IN (%d, %d) AND kind IN ('PHOTO', 'PDF')
                """.formatted(photoBatch, pdfBatch))).isEqualTo(2);
            assertThat(queryString(connection, """
                SELECT CONCAT(read_policy, ':', IF(source_object_version_id IS NULL, 'NULL', 'SET'))
                FROM data_file_access_tickets
                WHERE id = %d
                """.formatted(ticketId))).isEqualTo("STANDARD:NULL");
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM mobile_file_upload_requests
                WHERE batch_id = %d AND content_sha256 IS NULL AND attempt_count = 1
                """.formatted(pdfBatch))).isEqualTo(1);
        }
    }

    private static void migrate(String url, String target) {
        var configuration = Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("MINIAPP_DB0_TEST_USERNAME"),
                requiredEnvironment("MINIAPP_DB0_TEST_PASSWORD")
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
            requiredEnvironment("MINIAPP_DB0_TEST_USERNAME"),
            requiredEnvironment("MINIAPP_DB0_TEST_PASSWORD")
        );
    }

    private static void assertPermissionRoles(
        Connection connection,
        String permissionCode,
        String expectedRoles
    ) throws SQLException {
        assertThat(queryString(connection, """
            SELECT GROUP_CONCAT(role.code ORDER BY role.code SEPARATOR ',')
            FROM core_role_permissions assignment
            JOIN core_roles role ON role.id = assignment.role_id AND role.deleted = 0
            JOIN core_permissions permission
              ON permission.id = assignment.permission_id AND permission.deleted = 0
            WHERE assignment.deleted = 0
              AND permission.code = '%s'
            """.formatted(permissionCode))).isEqualTo(expectedRoles);
    }

    private static long insertBatch(Connection connection, String kind, int expectedSize)
        throws SQLException {
        execute(connection, """
            INSERT INTO mobile_file_upload_batches (
                project_id, user_id, client_batch_id, kind, expected_size, reserved_count
            ) VALUES (1, 1, '%s', '%s', %d, 0)
            """.formatted(unique("batch"), kind, expectedSize));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static Fixture insertObjectFixture(Connection connection) throws SQLException {
        long projectOneFile = insertFile(connection, 1L, "project-one.glb");
        long projectTwoFile = insertFile(connection, 2L, "project-two.glb");
        long projectOneObject = insertStorageObject(connection, "one");
        long projectTwoObject = insertStorageObject(connection, "two");
        long projectOneVersion = insertObjectVersion(
            connection, projectOneFile, projectOneObject, "1"
        );
        long projectTwoVersion = insertObjectVersion(
            connection, projectTwoFile, projectTwoObject, "1"
        );
        return new Fixture(
            projectOneFile,
            projectTwoFile,
            projectOneVersion,
            projectTwoVersion
        );
    }

    private static long insertFile(Connection connection, long projectId, String fileName)
        throws SQLException {
        execute(connection, """
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, checksum, process_status
            ) VALUES (
                %d, '%s', 'DOCUMENT', 'application/octet-stream', 128,
                'test://%s', '%s', 'PENDING'
            )
            """.formatted(
                projectId,
                fileName,
                unique("source"),
                "b".repeat(64)
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertStorageObject(Connection connection, String suffix)
        throws SQLException {
        execute(connection, """
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, checksum, size_bytes,
                source_provider, storage_state, migration_status
            ) VALUES (
                'MINIO', 'candidate-only', '%s', '%s', 128,
                'TEST', 'OBJECT_STORED', 'COMPLETED'
            )
            """.formatted(unique("objects-" + suffix), "c".repeat(64)));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertObjectVersion(
        Connection connection,
        long fileId,
        long storageObjectId,
        String version
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum, size_bytes
            ) VALUES (
                %d, %d, '%s', 1,
                'OBJECT_STORED', 'COMPLETED', '%s', 128
            )
            """.formatted(fileId, storageObjectId, version, "c".repeat(64)));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static void insertTicket(
        Connection connection,
        long fileId,
        Long sourceVersionId,
        String readPolicy
    ) throws SQLException {
        execute(connection, ticketSql(fileId, sourceVersionId, readPolicy));
    }

    private static String ticketSql(long fileId, Long sourceVersionId, String readPolicy) {
        return ticketSqlForProject(1L, fileId, sourceVersionId, readPolicy);
    }

    private static String ticketSqlForProject(
        long projectId,
        long fileId,
        Long sourceVersionId,
        String readPolicy
    ) {
        String source = sourceVersionId == null ? "NULL" : sourceVersionId.toString();
        return """
            INSERT INTO data_file_access_tickets (
                ticket, file_id, project_id, user_id, action, status,
                read_policy, source_object_version_id, expires_at
            ) VALUES (
                '%s', %d, %d, 1, 'PREVIEW', 'ACTIVE',
                '%s', %s, DATE_ADD(NOW(), INTERVAL 5 MINUTE)
            )
            """.formatted(unique("ticket"), fileId, projectId, readPolicy, source);
    }

    private static void assertSqlRejected(Connection connection, String sql) {
        assertThatThrownBy(() -> execute(connection, sql))
            .isInstanceOf(SQLException.class);
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static int queryInt(Connection connection, String sql) throws SQLException {
        return Math.toIntExact(queryLong(connection, sql));
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            assertThat(result.next()).isTrue();
            return result.getLong(1);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            assertThat(result.next()).isTrue();
            return result.getString(1);
        }
    }

    private static String showCreateTable(Connection connection, String table)
        throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SHOW CREATE TABLE " + table)) {
            assertThat(result.next()).isTrue();
            return result.getString(2).toLowerCase(Locale.ROOT);
        }
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record Fixture(
        long projectOneFile,
        long projectTwoFile,
        long projectOneVersion,
        long projectTwoVersion
    ) {
    }
}
