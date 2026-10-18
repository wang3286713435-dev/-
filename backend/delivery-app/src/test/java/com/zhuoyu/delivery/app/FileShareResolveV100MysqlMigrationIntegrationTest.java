package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class FileShareResolveV100MysqlMigrationIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_SHARE_V100_FRESH_URL", matches = ".+")
    void freshMysql84MigratesFromV1ToV100WithTheActiveScopeConstraint() {
        MysqlFixture fixture = fixture("FILE_SHARE_V100_FRESH_URL");

        migrate(fixture, "100");

        assertThat(fixture.jdbc().queryForObject("SELECT VERSION()", String.class))
            .startsWith("8.4.");
        assertThat(latestSuccessfulVersion(fixture.jdbc())).isEqualTo("100");
        assertThat(requiredInt(fixture.jdbc(), """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'data_file_share_grants'
              AND column_name IN (
                  'extract_code_ciphertext',
                  'extract_code_nonce',
                  'extract_code_key_version',
                  'active_scope_created_by',
                  'active_scope_project_id',
                  'active_scope_file_id',
                  'active_scope_revision_id'
              )
            """)).isEqualTo(7);
        assertThat(requiredInt(fixture.jdbc(), """
            SELECT COUNT(*)
            FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'data_file_share_grants'
              AND index_name = 'uk_file_share_active_scope'
            """)).isEqualTo(4);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_SHARE_V100_UPGRADE_URL", matches = ".+")
    void populatedV99UpgradeRevokesOlderDuplicatesAndRejectsASecondActiveScope() {
        MysqlFixture fixture = fixture("FILE_SHARE_V100_UPGRADE_URL");
        migrate(fixture, "99");
        LegacyDuplicateShares seed = seedLegacyDuplicateActiveShares(fixture.jdbc());

        migrate(fixture, "100");
        migrate(fixture, "100");

        assertThat(latestSuccessfulVersion(fixture.jdbc())).isEqualTo("100");
        assertThat(fixture.jdbc().queryForMap("""
            SELECT state, revoked_at, row_version
            FROM data_file_share_grants
            WHERE id = ?
            """, seed.revokedShareId()))
            .containsEntry("state", "REVOKED")
            .containsEntry("row_version", 1L)
            .satisfies(row -> assertThat(row.get("revoked_at")).isNotNull());
        assertThat(fixture.jdbc().queryForMap("""
            SELECT state, extract_code_ciphertext, extract_code_nonce,
                   extract_code_key_version, active_scope_created_by,
                   active_scope_project_id, active_scope_file_id,
                   active_scope_revision_id
            FROM data_file_share_grants
            WHERE id = ?
            """, seed.retainedShareId()))
            .containsEntry("state", "ACTIVE")
            .containsEntry("active_scope_created_by", 1L)
            .containsEntry("active_scope_project_id", 1L)
            .containsEntry("active_scope_file_id", seed.fileId())
            .containsEntry("active_scope_revision_id", seed.revisionId())
            .containsEntry("extract_code_ciphertext", null)
            .containsEntry("extract_code_nonce", null)
            .containsEntry("extract_code_key_version", null);
        assertThat(requiredInt(fixture.jdbc(), """
            SELECT COUNT(*)
            FROM data_file_share_grants
            WHERE created_by = 1 AND project_id = 1 AND file_id = ?
              AND revision_id = ? AND deleted = 0
              AND state IN ('ACTIVE', 'PENDING_CACHE')
            """, seed.fileId(), seed.revisionId())).isEqualTo(1);
        assertThat(fixture.jdbc().queryForMap("""
            SELECT state, deleted
            FROM data_file_share_access_sessions
            WHERE share_grant_id = ?
            """, seed.revokedShareId()))
            .containsEntry("state", "REVOKED")
            .containsEntry("deleted", 1);
        assertThat(fixture.jdbc().queryForMap("""
            SELECT state, deleted
            FROM data_file_share_download_sessions
            WHERE share_grant_id = ?
            """, seed.revokedShareId()))
            .containsEntry("state", "REVOKED")
            .containsEntry("deleted", 1);
        assertThat(fixture.jdbc().queryForMap("""
            SELECT state, deleted
            FROM data_file_share_access_sessions
            WHERE share_grant_id = ?
            """, seed.retainedShareId()))
            .containsEntry("state", "VERIFIED")
            .containsEntry("deleted", 0);
        assertThat(fixture.jdbc().queryForMap("""
            SELECT state, deleted
            FROM data_file_share_download_sessions
            WHERE share_grant_id = ?
            """, seed.retainedShareId()))
            .containsEntry("state", "ACTIVE")
            .containsEntry("deleted", 0);
        assertThat(fixture.jdbc().queryForMap("""
            SELECT state, active_reference_count, deleted
            FROM data_file_delivery_cache_entries
            WHERE id = ?
            """, seed.cacheId()))
            .containsEntry("state", "READY")
            .containsEntry("active_reference_count", 1)
            .containsEntry("deleted", 0);
        assertThat(requiredInt(fixture.jdbc(), """
            SELECT COUNT(*)
            FROM core_audit_logs
            WHERE action_code = 'file.share.migration.revoke-duplicate'
              AND target_type = 'FILE_SHARE'
              AND target_id = '00000000-0000-0000-0000-000000000198'
            """)).isEqualTo(1);

        assertThatThrownBy(() -> fixture.jdbc().update("""
            INSERT INTO data_file_share_grants (
                share_uuid, public_token_digest, extract_code_digest,
                cache_entry_id, project_id, file_id, revision_id, source_checksum,
                opaque_file_id, opaque_revision_id, created_by, source_client,
                file_name, size_bytes, mime_type, expires_at,
                max_downloads, used_downloads, state
            ) VALUES (
                '00000000-0000-0000-0000-000000000299', REPEAT('e', 64),
                REPEAT('f', 64), ?, 1, ?, ?, REPEAT('a', 64),
                'of_v100_duplicate', 'or_v100_duplicate', 1, 'MOBILE',
                'legacy-share-v100.pdf', 1024, 'application/pdf',
                '2030-01-01 00:00:00', 10, 0, 'ACTIVE'
            )
            """, seed.cacheId(), seed.fileId(), seed.revisionId()))
            .isInstanceOf(DuplicateKeyException.class);
    }

    private static LegacyDuplicateShares seedLegacyDuplicateActiveShares(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, version_no, process_status
            ) VALUES (
                1, 'legacy-share-v100.pdf', 'DOCUMENT', 'application/pdf', 1024,
                'object://isolated-v100-source', 'V1', 'READY'
            )
            """);
        long fileId = requiredLong(jdbc, """
            SELECT id FROM data_file_resources
            WHERE project_id = 1 AND storage_uri = 'object://isolated-v100-source'
            """);
        jdbc.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, object_version, checksum,
                content_type, size_bytes, storage_state, migration_status
            ) VALUES (
                'MINIO', 'isolated', 'v100/source', 'v100-source-version',
                REPEAT('a', 64), 'application/pdf', 1024,
                'OBJECT_STORED', 'NOT_REQUIRED'
            )
            """);
        long storageObjectId = requiredLong(jdbc, """
            SELECT id FROM data_storage_objects
            WHERE provider = 'MINIO' AND bucket = 'isolated'
              AND object_key = 'v100/source'
            """);
        jdbc.update("""
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active, storage_state,
                migration_status, checksum, content_type, size_bytes
            ) VALUES (
                ?, ?, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
                REPEAT('a', 64), 'application/pdf', 1024
            )
            """, fileId, storageObjectId);
        long objectVersionId = requiredLong(jdbc, """
            SELECT id FROM data_file_object_versions
            WHERE file_id = ? AND storage_object_id = ?
            """, fileId, storageObjectId);
        jdbc.update("""
            INSERT INTO data_file_revisions (
                project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type, size_bytes,
                checksum, status, uploaded_by
            ) VALUES (
                1, ?, 1, 'V1', 'v100-upgrade-fixture', 'legacy-share-v100.pdf',
                'application/pdf', 1024, REPEAT('a', 64), 'READY', 1
            )
            """, fileId);
        long revisionId = requiredLong(jdbc, """
            SELECT id FROM data_file_revisions
            WHERE source_upload_session_id = 'v100-upgrade-fixture'
            """);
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
            WHERE project_id = 1 AND file_id = ? AND revision_id = ?
              AND object_version_id = ? AND binding_type = 'UPLOAD_SOURCE'
            """, fileId, revisionId, objectVersionId);
        jdbc.update("""
            INSERT INTO data_file_delivery_cache_entries (
                cache_uuid, project_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                source_checksum, source_size_bytes, source_mime_type,
                requested_by, provider_object_ref, state, uploaded_bytes
            ) VALUES (
                '00000000-0000-0000-0000-000000000199', 1, ?, ?, ?, ?,
                REPEAT('a', 64), 1024, 'application/pdf', 1,
                'isolated/v100/source', 'READY', 1024
            )
            """, fileId, revisionId, revisionObjectId, objectVersionId);
        long cacheId = requiredLong(jdbc, """
            SELECT id FROM data_file_delivery_cache_entries
            WHERE cache_uuid = '00000000-0000-0000-0000-000000000199'
            """);
        jdbc.update("""
            INSERT INTO data_file_share_grants (
                share_uuid, public_token_digest, extract_code_digest,
                cache_entry_id, project_id, file_id, revision_id, source_checksum,
                opaque_file_id, opaque_revision_id, created_by, source_client,
                file_name, size_bytes, mime_type, expires_at,
                max_downloads, used_downloads, state
            ) VALUES (
                '00000000-0000-0000-0000-000000000198', REPEAT('b', 64),
                REPEAT('c', 64), ?, 1, ?, ?, REPEAT('a', 64),
                'of_v100_legacy', 'or_v100_legacy', 1, 'MOBILE',
                'legacy-share-v100.pdf', 1024, 'application/pdf',
                '2030-01-01 00:00:00', 10, 0, 'ACTIVE'
            )
            """, cacheId, fileId, revisionId);
        long revokedShareId = requiredLong(jdbc, """
            SELECT id FROM data_file_share_grants
            WHERE share_uuid = '00000000-0000-0000-0000-000000000198'
            """);
        jdbc.update("""
            UPDATE data_file_share_grants
            SET created_at = '2026-01-01 00:00:00'
            WHERE id = ?
            """, revokedShareId);
        jdbc.update("""
            INSERT INTO data_file_share_grants (
                share_uuid, public_token_digest, extract_code_digest,
                cache_entry_id, project_id, file_id, revision_id, source_checksum,
                opaque_file_id, opaque_revision_id, created_by, source_client,
                file_name, size_bytes, mime_type, expires_at,
                max_downloads, used_downloads, state, created_at
            ) VALUES (
                '00000000-0000-0000-0000-000000000197', REPEAT('d', 64),
                REPEAT('e', 64), ?, 1, ?, ?, REPEAT('a', 64),
                'of_v100_retained', 'or_v100_retained', 1, 'MOBILE',
                'legacy-share-v100.pdf', 1024, 'application/pdf',
                '2030-01-01 00:00:00', 10, 0, 'ACTIVE',
                '2026-01-02 00:00:00'
            )
            """, cacheId, fileId, revisionId);
        long retainedShareId = requiredLong(jdbc, """
            SELECT id FROM data_file_share_grants
            WHERE share_uuid = '00000000-0000-0000-0000-000000000197'
            """);
        jdbc.update("""
            UPDATE data_file_delivery_cache_entries
            SET active_reference_count = 2
            WHERE id = ?
            """, cacheId);
        long revokedAccessSessionId = seedAccessSession(
            jdbc, revokedShareId, "f", "1"
        );
        long retainedAccessSessionId = seedAccessSession(
            jdbc, retainedShareId, "2", "3"
        );
        seedDownloadSession(jdbc, revokedShareId, revokedAccessSessionId, "4", "5");
        seedDownloadSession(jdbc, retainedShareId, retainedAccessSessionId, "6", "7");
        return new LegacyDuplicateShares(
            revokedShareId, retainedShareId, cacheId, fileId, revisionId
        );
    }

    private static long seedAccessSession(
        JdbcTemplate jdbc,
        long shareId,
        String sessionDigestCharacter,
        String fingerprintDigestCharacter
    ) {
        jdbc.update("""
            INSERT INTO data_file_share_access_sessions (
                share_grant_id, session_digest, recipient_fingerprint_digest,
                expires_at, state
            ) VALUES (?, REPEAT(?, 64), REPEAT(?, 64),
                      '2030-01-01 00:00:00', 'VERIFIED')
            """, shareId, sessionDigestCharacter, fingerprintDigestCharacter);
        return requiredLong(jdbc, """
            SELECT id FROM data_file_share_access_sessions
            WHERE share_grant_id = ?
            """, shareId);
    }

    private static void seedDownloadSession(
        JdbcTemplate jdbc,
        long shareId,
        long accessSessionId,
        String sessionDigestCharacter,
        String countKeyDigestCharacter
    ) {
        jdbc.update("""
            INSERT INTO data_file_share_download_sessions (
                share_grant_id, access_session_id, download_session_digest,
                count_key_digest, expires_at, state
            ) VALUES (?, ?, REPEAT(?, 64), REPEAT(?, 64),
                      '2030-01-01 00:00:00', 'ACTIVE')
            """, shareId, accessSessionId,
            sessionDigestCharacter, countKeyDigestCharacter);
    }

    private static MysqlFixture fixture(String urlName) {
        return new MysqlFixture(
            required(urlName),
            required("FILE_SHARE_V100_MYSQL_USERNAME"),
            required("FILE_SHARE_V100_MYSQL_PASSWORD")
        );
    }

    private static void migrate(MysqlFixture fixture, String target) {
        Flyway.configure()
            .dataSource(fixture.url(), fixture.username(), fixture.password())
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static String latestSuccessfulVersion(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class);
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql, Object... arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments);
        if (value == null) {
            throw new IllegalStateException("Required integration id is missing");
        }
        return value;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record MysqlFixture(String url, String username, String password) {

        JdbcTemplate jdbc() {
            return new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        }
    }

    private record LegacyDuplicateShares(
        long revokedShareId,
        long retainedShareId,
        long cacheId,
        long fileId,
        long revisionId
    ) {
    }
}
