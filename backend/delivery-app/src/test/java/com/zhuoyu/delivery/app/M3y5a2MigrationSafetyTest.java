package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.app.migration.M3y5a2V60MigrationPreflight;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class M3y5a2MigrationSafetyTest {

    private static final Path MIGRATION_DIR = Path.of("src/main/resources/db/migration");
    private static final Path V60 = MIGRATION_DIR.resolve(
        "V60__m3y5a2_dynamic_nas_source_binding.sql");
    private static final Path V61 = MIGRATION_DIR.resolve(
        "V61__m3y5a2_d1_high_confidence_governance.sql");
    private static final String V60_SHA256 =
        "f14a5fd569e8abeac7fa07cf2df7939974d2b7769643c05342b327683b373bda";

    @Test
    void v60RemainsByteIdenticalAndV61AddsDurablePostScanEvidence() throws Exception {
        assertThat(V60).exists();
        assertThat(sha256(Files.readAllBytes(V60))).isEqualTo(V60_SHA256);

        assertThat(V61).exists();
        assertThat(Files.readString(V61))
            .contains("candidate_identity_hash CHAR(64)")
            .contains("rule_version VARCHAR(32)")
            .contains("aggregation_key CHAR(64)")
            .contains("stable_observation_count INT")
            .contains("data_file_source_governance_observations")
            .contains("complete_recursive_scan TINYINT")
            .contains("successful_scan TINYINT")
            .contains("full_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin")
            .contains("data_file_source_governance_executions")
            .contains("before_snapshot_json JSON NOT NULL")
            .contains("rollback_snapshot_json JSON");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "M3Y5A2_V60_FRESH_URL", matches = ".+")
    void freshV1ToV60MigratesWithoutChangingV60() throws Exception {
        String url = requiredEnvironment("M3Y5A2_V60_FRESH_URL");
        migrate(url, "60");

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM flyway_schema_history
                WHERE version = '60' AND success = 1
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                      'data_file_source_bindings',
                      'data_file_source_governance_items'
                  )
                """)).isEqualTo(2L);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "M3Y5A2_V60_UPGRADE_URL", matches = ".+")
    void v59ToV60BackfillsOneCanonicalShaVersionThenV61AddsEvidenceTables() throws Exception {
        String url = requiredEnvironment("M3Y5A2_V60_UPGRADE_URL");
        migrate(url, "59");
        long fileId;
        try (Connection connection = connection(url)) {
            fileId = insertNasFile(connection, "clean-upgrade.bin", "a".repeat(64));
            long objectId = insertObject(connection, "clean", "a".repeat(64));
            insertObjectVersion(connection, fileId, objectId, "a".repeat(64), true);
        }

        preflight(url);
        migrate(url, "60");
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM data_file_source_bindings
                WHERE file_id = %d AND checksum = '%s'
                """.formatted(fileId, "a".repeat(64)))).isEqualTo(1L);
            execute(connection, """
                INSERT INTO data_file_source_governance_items (
                    project_id, observed_path_digest, evidence_kind,
                    candidate_binding_ids_json, observed_size_bytes,
                    observed_checksum, governance_status, evidence_hash
                ) VALUES (
                    1, '%s', 'UNIQUE_CHECKSUM_RELOCATION_CANDIDATE',
                    JSON_ARRAY(), 128, '%s', 'PENDING', '%s'
                )
                """.formatted("c".repeat(64), "a".repeat(64), "d".repeat(64)));
            execute(connection, """
                INSERT INTO data_file_source_governance_items (
                    project_id, observed_path_digest, evidence_kind,
                    candidate_binding_ids_json, observed_size_bytes,
                    observed_checksum, governance_status, evidence_hash
                ) VALUES (
                    1, '%s', 'UNIQUE_CHECKSUM_RELOCATION_CANDIDATE',
                    JSON_ARRAY(), 128, '%s', 'PENDING', '%s'
                )
                """.formatted("e".repeat(64), "a".repeat(64), "f".repeat(64)));
        }

        migrate(url, "61");
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                      'data_file_source_governance_observations',
                      'data_file_source_governance_executions'
                  )
                """)).isEqualTo(2L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM data_file_source_governance_items
                WHERE candidate_identity_hash IS NOT NULL
                  AND aggregation_key IS NOT NULL
                  AND rule_version = 'M3Y5A2-D1-R1'
                  AND last_evidence_at IS NOT NULL
                """)).isEqualTo(2L);
            assertThat(queryLong(connection, """
                SELECT COUNT(DISTINCT aggregation_key)
                FROM data_file_source_governance_items
                WHERE evidence_kind = 'UNIQUE_CHECKSUM_RELOCATION_CANDIDATE'
                """)).isEqualTo(2L);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "M3Y5A2_V60_MULTI_ACTIVE_URL", matches = ".+")
    void v60PreflightBlocksHistoricalMultipleActiveObjectVersionsBeforeFlywayWrites() throws Exception {
        String url = requiredEnvironment("M3Y5A2_V60_MULTI_ACTIVE_URL");
        migrate(url, "59");
        try (Connection connection = connection(url)) {
            long fileId = insertNasFile(connection, "multi-active.bin", "b".repeat(64));
            insertObjectVersion(
                connection, fileId, insertObject(connection, "multi-one", "b".repeat(64)),
                "b".repeat(64), true);
            insertObjectVersion(
                connection, fileId, insertObject(connection, "multi-two", "b".repeat(64)),
                "b".repeat(64), true);
        }

        assertThatThrownBy(() -> preflight(url))
            .isInstanceOf(FlywayException.class)
            .hasMessageContaining(M3y5a2V60MigrationPreflight.BLOCK_CODE)
            .hasMessageContaining("multipleActiveVersionFiles=1");
        assertStillAtV59(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "M3Y5A2_V60_NON_SHA_URL", matches = ".+")
    void v60PreflightBlocksNonShaChecksumBeforeChar64Backfill() throws Exception {
        String url = requiredEnvironment("M3Y5A2_V60_NON_SHA_URL");
        migrate(url, "59");
        try (Connection connection = connection(url)) {
            long fileId = insertNasFile(connection, "legacy-checksum.bin", "legacy-md5");
            insertObjectVersion(
                connection, fileId, insertObject(connection, "legacy", "legacy-md5"),
                "legacy-md5", true);
        }

        assertThatThrownBy(() -> preflight(url))
            .isInstanceOf(FlywayException.class)
            .hasMessageContaining(M3y5a2V60MigrationPreflight.BLOCK_CODE)
            .hasMessageContaining("invalidChecksumFiles=1");
        assertStillAtV59(url);
    }

    private static void assertStillAtV59(String url) throws SQLException {
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT MAX(CAST(version AS UNSIGNED))
                FROM flyway_schema_history
                WHERE version IS NOT NULL
                """)).isEqualTo(59L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name = 'data_file_source_bindings'
                """)).isZero();
        }
    }

    private static void preflight(String url) {
        new M3y5a2V60MigrationPreflight().validate(dataSource(url));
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
        return new DriverManagerDataSource(
            url,
            requiredEnvironment("M3Y5A2_MIGRATION_TEST_USERNAME"),
            requiredEnvironment("M3Y5A2_MIGRATION_TEST_PASSWORD"));
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(
            url,
            requiredEnvironment("M3Y5A2_MIGRATION_TEST_USERNAME"),
            requiredEnvironment("M3Y5A2_MIGRATION_TEST_PASSWORD"));
    }

    private static long insertNasFile(Connection connection, String name, String checksum)
        throws SQLException {
        execute(connection, """
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, storage_provider, storage_key, checksum, process_status
            ) VALUES (
                1, '%s', 'DOCUMENT', 'application/octet-stream', 128,
                'nas:///isolated/%s', 'NAS', '/isolated/%s', '%s', 'PENDING'
            )
            """.formatted(name, unique("uri"), unique("key"), checksum));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertObject(Connection connection, String suffix, String checksum)
        throws SQLException {
        execute(connection, """
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, checksum, size_bytes,
                source_provider, storage_state, migration_status
            ) VALUES (
                'MINIO', 'm3y5a2-isolated', '%s', '%s', 128,
                'TEST', 'OBJECT_STORED', 'COMPLETED'
            )
            """.formatted(unique("object-" + suffix), checksum));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static void insertObjectVersion(
        Connection connection,
        long fileId,
        long objectId,
        String checksum,
        boolean active
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum, size_bytes
            ) VALUES (
                %d, %d, '%s', %d,
                'OBJECT_STORED', 'COMPLETED', '%s', 128
            )
            """.formatted(
                fileId, objectId, unique("version"), active ? 1 : 0, checksum));
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getLong(1);
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(bytes));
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
}
