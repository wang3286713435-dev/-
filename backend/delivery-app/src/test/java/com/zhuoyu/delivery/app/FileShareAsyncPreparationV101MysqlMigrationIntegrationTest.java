package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class FileShareAsyncPreparationV101MysqlMigrationIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_SHARE_V101_FRESH_URL", matches = ".+")
    void freshMysql84MigratesThroughV101() {
        Fixture fixture = fixture("FILE_SHARE_V101_FRESH_URL");

        migrate(fixture, "101");

        assertThat(fixture.jdbc().queryForObject("SELECT VERSION()", String.class))
            .startsWith("8.4.");
        assertThat(latestVersion(fixture.jdbc())).isEqualTo("101");
        assertThat(requiredInt(fixture.jdbc(), """
            SELECT COUNT(*) FROM information_schema.columns
             WHERE table_schema = DATABASE()
               AND table_name = 'data_file_share_grants'
               AND column_name IN (
                   'requested_expiry_days',
                   'preparation_deadline_at',
                   'activated_at'
               )
            """)).isEqualTo(3);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_SHARE_V101_UPGRADE_URL", matches = ".+")
    void populatedV100UpgradeStopsThePendingExpiryClockWithoutChangingIdentity() {
        Fixture fixture = fixture("FILE_SHARE_V101_UPGRADE_URL");
        migrate(fixture, "100");
        seedPendingShare(fixture.jdbc());

        migrate(fixture, "101");
        migrate(fixture, "101");

        assertThat(latestVersion(fixture.jdbc())).isEqualTo("101");
        Map<String, Object> row = fixture.jdbc().queryForMap("""
            SELECT share_uuid, state, requested_expiry_days,
                   preparation_deadline_at, activated_at, expires_at
              FROM data_file_share_grants
             WHERE share_uuid = '00000000-0000-0000-0000-000000000401'
            """);
        assertThat(row)
            .containsEntry("share_uuid", "00000000-0000-0000-0000-000000000401")
            .containsEntry("state", "PENDING_CACHE")
            .containsEntry("requested_expiry_days", 3)
            .containsEntry("activated_at", null)
            .containsEntry("expires_at", null);
        assertThat(row.get("preparation_deadline_at")).isNotNull();
    }

    private static void seedPendingShare(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, version_no, process_status
            ) VALUES (
                1, 'async-share.pdf', 'DOCUMENT', 'application/pdf', 1024,
                'object://isolated-v101-source', 'V1', 'READY'
            )
            """);
        long fileId = requiredLong(jdbc, """
            SELECT id FROM data_file_resources
             WHERE project_id = 1
               AND storage_uri = 'object://isolated-v101-source'
               AND deleted = 0
            """);
        jdbc.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, object_version, checksum,
                content_type, size_bytes, storage_state, migration_status
            ) VALUES (
                'MINIO', 'isolated', 'v101/source', 'v101-source-version',
                REPEAT('a', 64), 'application/pdf', 1024,
                'OBJECT_STORED', 'NOT_REQUIRED'
            )
            """);
        long storageObjectId = requiredLong(jdbc, """
            SELECT id FROM data_storage_objects
             WHERE provider = 'MINIO'
               AND bucket = 'isolated'
               AND object_key = 'v101/source'
               AND object_version = 'v101-source-version'
            """);
        jdbc.update("""
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active, storage_state,
                migration_status, checksum, content_type, size_bytes
            ) VALUES (?, ?, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
                      REPEAT('a', 64), 'application/pdf', 1024)
            """, fileId, storageObjectId);
        long objectVersionId = requiredLong(jdbc, """
            SELECT id FROM data_file_object_versions
             WHERE file_id = %d AND storage_object_id = %d
            """.formatted(fileId, storageObjectId));
        jdbc.update("""
            INSERT INTO data_file_revisions (
                project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type, size_bytes,
                checksum, status, uploaded_by
            ) VALUES (
                1, ?, 1, 'V1', 'v101-upgrade-fixture', 'async-share.pdf',
                'application/pdf', 1024, REPEAT('a', 64), 'READY', 1
            )
            """, fileId);
        long revisionId = requiredLong(jdbc, """
            SELECT id FROM data_file_revisions
             WHERE project_id = 1
               AND file_id = %d
               AND source_upload_session_id = 'v101-upgrade-fixture'
            """.formatted(fileId));
        jdbc.update(
            "UPDATE data_file_resources SET current_revision_id = ? WHERE id = ?",
            revisionId, fileId
        );
        jdbc.update("""
            INSERT INTO data_file_revision_objects (
                project_id, file_id, revision_id, object_version_id,
                binding_type, current_read, created_by
            ) VALUES (1, ?, ?, ?, 'UPLOAD_SOURCE', 1, 1)
            """, fileId, revisionId, objectVersionId);
        long revisionObjectId = requiredLong(jdbc, """
            SELECT id FROM data_file_revision_objects
             WHERE project_id = 1
               AND file_id = %d
               AND revision_id = %d
               AND object_version_id = %d
            """.formatted(fileId, revisionId, objectVersionId));
        jdbc.update("""
            INSERT INTO data_file_delivery_cache_entries (
                cache_uuid, project_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                source_checksum, source_size_bytes, source_mime_type,
                requested_by, provider_object_ref, state
            ) VALUES (
                '00000000-0000-0000-0000-000000000402', 1, ?, ?, ?, ?,
                REPEAT('a', 64), 1024, 'application/pdf', 1,
                'isolated/v101/source', 'QUEUED'
            )
            """, fileId, revisionId, revisionObjectId, objectVersionId);
        long cacheId = requiredLong(jdbc, """
            SELECT id FROM data_file_delivery_cache_entries
             WHERE cache_uuid = '00000000-0000-0000-0000-000000000402'
            """);
        jdbc.update("""
            INSERT INTO data_file_delivery_cache_attempts (
                cache_entry_id, attempt_no, state
            ) VALUES (?, 1, 'PENDING')
            """, cacheId);
        jdbc.update("""
            INSERT INTO data_file_share_grants (
                share_uuid, public_token_digest, extract_code_digest,
                extract_code_ciphertext, extract_code_nonce, extract_code_key_version,
                cache_entry_id, project_id, file_id, revision_id, source_checksum,
                opaque_file_id, opaque_revision_id, created_by, source_client,
                file_name, size_bytes, mime_type, expires_at,
                max_downloads, used_downloads, state, created_at
            ) VALUES (
                '00000000-0000-0000-0000-000000000401',
                REPEAT('b', 64), REPEAT('c', 64), 'cipher', 'nonce', 'v1',
                ?, 1, ?, ?, REPEAT('a', 64), 'of_v101', 'or_v101', 1, 'MOBILE',
                'async-share.pdf', 1024, 'application/pdf',
                '2026-08-23 00:00:00', 10, 0, 'PENDING_CACHE',
                '2026-08-20 00:00:00'
            )
            """, cacheId, fileId, revisionId);
    }

    private static void migrate(Fixture fixture, String target) {
        Flyway.configure()
            .dataSource(fixture.dataSource())
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static String latestVersion(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT version FROM flyway_schema_history
             WHERE success = 1 AND version IS NOT NULL
             ORDER BY installed_rank DESC LIMIT 1
            """, String.class);
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        if (value == null) throw new IllegalStateException("expected one value");
        return value;
    }

    private static Fixture fixture(String urlName) {
        String url = required(urlName);
        DriverManagerDataSource source = new DriverManagerDataSource(
            url, required("FILE_SHARE_V101_USERNAME"), required("FILE_SHARE_V101_PASSWORD")
        );
        return new Fixture(source, new JdbcTemplate(source));
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record Fixture(DriverManagerDataSource dataSource, JdbcTemplate jdbc) {
    }
}
