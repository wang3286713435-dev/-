package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.thumbnail.AuthoritativeFileThumbnailResolver;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailAccessTicketRepository;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailBindingRepository;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailTarget;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class UnifiedFileThumbnailV99MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIFIED_FILE_THUMBNAIL_V99_FRESH_URL", matches = ".+")
    void freshMysql84V1ToV99CreatesOnlyOpaqueThumbnailLedgers() {
        MysqlFixture fixture = fixture("UNIFIED_FILE_THUMBNAIL_V99_FRESH_URL");

        migrate(fixture, "99");

        JdbcTemplate jdbc = fixture.jdbc();
        assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.4.");
        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("99");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name IN (
                  'data_file_thumbnail_bindings',
                  'data_file_thumbnail_access_tickets'
              )
            """)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name IN (
                  'data_file_thumbnail_bindings',
                  'data_file_thumbnail_access_tickets'
              )
              AND LOWER(column_name) IN (
                  'bucket', 'object_key', 'storage_uri', 'nas_path',
                  'provider_path', 'source_path'
              )
            """)).isZero();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIFIED_FILE_THUMBNAIL_V99_UPGRADE_URL", matches = ".+")
    void populatedV98ToV99PinsOnlyTheExactCurrentRevisionAndRejectsStaleScope() {
        MysqlFixture fixture = fixture("UNIFIED_FILE_THUMBNAIL_V99_UPGRADE_URL");
        migrate(fixture, "98");
        ThumbnailSeed seed = seedCurrentPreview(fixture.jdbc());

        migrate(fixture, "99");

        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(
            fixture.dataSource()
        );
        AuthoritativeFileThumbnailResolver resolver =
            new AuthoritativeFileThumbnailResolver(named);
        FileThumbnailTarget target = resolver.findCurrent(
            seed.projectId(), seed.fileId(), seed.revisionId()
        ).orElseThrow();
        assertThat(target.source().name()).isEqualTo("FILE_PREVIEW");
        assertThat(target.thumbnailStorageObjectId()).isEqualTo(seed.thumbnailObjectId());
        assertThat(target.sourceObjectVersionId()).isEqualTo(seed.sourceVersionId());

        FileThumbnailBindingRepository bindings =
            new FileThumbnailBindingRepository(named, resolver);
        TransactionTemplate transaction = new TransactionTemplate(
            new DataSourceTransactionManager(fixture.dataSource())
        );
        FileThumbnailBindingRepository.BindingRow first = transaction.execute(
            status -> bindings.replaceCurrent(target)
        );
        FileThumbnailBindingRepository.BindingRow replay = transaction.execute(
            status -> bindings.replaceCurrent(target)
        );
        assertThat(first).isNotNull();
        assertThat(replay).isNotNull();
        assertThat(replay.id()).isEqualTo(first.id());
        assertThat(requiredInt(fixture.jdbc(), """
            SELECT COUNT(*) FROM data_file_thumbnail_bindings
            WHERE project_id = ? AND file_id = ? AND revision_id = ?
              AND status = 'READY' AND current_token = 0
            """, seed.projectId(), seed.fileId(), seed.revisionId())).isEqualTo(1);

        FileThumbnailAccessTicketRepository tickets =
            new FileThumbnailAccessTicketRepository(named);
        tickets.insert(new FileThumbnailAccessTicketRepository.IssueRow(
            "a".repeat(64), "MOBILE", seed.userId(), 700L, null, 0L,
            seed.projectId(), seed.fileId(), "lfh_v99_file", seed.revisionId(),
            "lrh_v99_revision", seed.sourceVersionId(), first.id(), first.rowVersion(),
            seed.thumbnailObjectId(), "FILE_PREVIEW", seed.previewArtifactId(),
            "image/png", "b".repeat(64), 3L,
            Instant.parse("2026-08-18T00:00:00Z")
        ));
        assertThat(tickets.findForUpdate("a".repeat(64))).get()
            .satisfies(ticket -> {
                assertThat(ticket.projectId()).isEqualTo(seed.projectId());
                assertThat(ticket.fileId()).isEqualTo(seed.fileId());
                assertThat(ticket.revisionId()).isEqualTo(seed.revisionId());
                assertThat(ticket.memberId()).isNull();
            });

        long nextRevisionId = insertNextRevision(fixture.jdbc(), seed);
        fixture.jdbc().update(
            "UPDATE data_file_resources SET current_revision_id = ? WHERE id = ?",
            nextRevisionId, seed.fileId()
        );
        assertThat(resolver.findCurrent(
            seed.projectId(), seed.fileId(), seed.revisionId()
        )).isEmpty();
        assertThat(resolver.findCurrent(
            seed.projectId() + 999_999L, seed.fileId(), seed.revisionId()
        )).isEmpty();
        assertThat(latestSuccessfulVersion(fixture.jdbc())).isEqualTo("99");
    }

    private static ThumbnailSeed seedCurrentPreview(JdbcTemplate jdbc) {
        long projectId = requiredLong(jdbc, "SELECT id FROM core_projects ORDER BY id LIMIT 1");
        long userId = requiredLong(jdbc, "SELECT id FROM core_users ORDER BY id LIMIT 1");
        String suffix = UUID.randomUUID().toString();
        String sourceChecksum = "a".repeat(64);
        String thumbnailChecksum = "b".repeat(64);
        jdbc.update("""
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, checksum, version_no, process_status, created_by
            ) VALUES (?, 'thumbnail-v99.pdf', 'DOCUMENT', 'application/pdf', 4096,
                ?, ?, 'V1', 'READY', ?)
            """, projectId, "object://thumbnail-v99/" + suffix, sourceChecksum, userId);
        long fileId = requiredLong(jdbc, """
            SELECT id FROM data_file_resources
            WHERE project_id = ? AND storage_uri = ?
            """, projectId, "object://thumbnail-v99/" + suffix);

        jdbc.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, checksum, content_type,
                size_bytes, storage_state, migration_status
            ) VALUES ('MINIO', 'isolated', ?, ?, 'application/pdf',
                4096, 'OBJECT_STORED', 'NOT_REQUIRED')
            """, "source/" + suffix, sourceChecksum);
        long sourceObjectId = requiredLong(jdbc, """
            SELECT id FROM data_storage_objects
            WHERE provider = 'MINIO' AND bucket = 'isolated' AND object_key = ?
            """, "source/" + suffix);
        jdbc.update("""
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active, storage_state,
                migration_status, checksum, content_type, size_bytes
            ) VALUES (?, ?, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
                ?, 'application/pdf', 4096)
            """, fileId, sourceObjectId, sourceChecksum);
        long sourceVersionId = requiredLong(jdbc, """
            SELECT id FROM data_file_object_versions
            WHERE file_id = ? AND storage_object_id = ?
            """, fileId, sourceObjectId);
        jdbc.update("""
            INSERT INTO data_file_revisions (
                project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type,
                size_bytes, checksum, status, uploaded_by
            ) VALUES (?, ?, 1, 'V1', ?, 'thumbnail-v99.pdf',
                'application/pdf', 4096, ?, 'READY', ?)
            """, projectId, fileId, "thumbnail-v99-" + suffix, sourceChecksum, userId);
        long revisionId = requiredLong(jdbc, """
            SELECT id FROM data_file_revisions WHERE source_upload_session_id = ?
            """, "thumbnail-v99-" + suffix);
        jdbc.update(
            "UPDATE data_file_resources SET current_revision_id = ? WHERE id = ?",
            revisionId, fileId
        );
        jdbc.update("""
            INSERT INTO data_file_revision_objects (
                project_id, file_id, revision_id, object_version_id,
                binding_type, current_read, created_by
            ) VALUES (?, ?, ?, ?, 'UPLOAD_SOURCE', 1, ?)
            """, projectId, fileId, revisionId, sourceVersionId, userId);

        jdbc.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, checksum, content_type,
                size_bytes, storage_state, migration_status
            ) VALUES ('MINIO', 'isolated', ?, ?, 'image/png',
                3, 'OBJECT_STORED', 'NOT_REQUIRED')
            """, "thumbnail/" + suffix, thumbnailChecksum);
        long thumbnailObjectId = requiredLong(jdbc, """
            SELECT id FROM data_storage_objects
            WHERE provider = 'MINIO' AND bucket = 'isolated' AND object_key = ?
            """, "thumbnail/" + suffix);
        jdbc.update("""
            INSERT INTO data_preview_artifacts (
                file_id, source_object_version_id, storage_object_id,
                artifact_type, provider, content_type, checksum, size_bytes,
                preview_status, storage_state, created_by
            ) VALUES (?, ?, ?, 'THUMBNAIL', 'NATIVE', 'image/png', ?, 3,
                'AVAILABLE', 'OBJECT_STORED', ?)
            """, fileId, sourceVersionId, thumbnailObjectId, thumbnailChecksum, userId);
        long previewArtifactId = requiredLong(jdbc, """
            SELECT id FROM data_preview_artifacts
            WHERE file_id = ? AND storage_object_id = ? AND artifact_type = 'THUMBNAIL'
            """, fileId, thumbnailObjectId);
        return new ThumbnailSeed(
            projectId, userId, fileId, revisionId, sourceVersionId,
            thumbnailObjectId, previewArtifactId, suffix
        );
    }

    private static long insertNextRevision(JdbcTemplate jdbc, ThumbnailSeed seed) {
        jdbc.update("""
            INSERT INTO data_file_revisions (
                project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type,
                size_bytes, checksum, status, uploaded_by
            ) VALUES (?, ?, 2, 'V2', ?, 'thumbnail-v99.pdf',
                'application/pdf', 4096, ?, 'READY', ?)
            """, seed.projectId(), seed.fileId(), "thumbnail-v99-next-" + seed.suffix(),
            "c".repeat(64), seed.userId());
        return requiredLong(jdbc, """
            SELECT id FROM data_file_revisions WHERE source_upload_session_id = ?
            """, "thumbnail-v99-next-" + seed.suffix());
    }

    private static MysqlFixture fixture(String urlName) {
        return new MysqlFixture(
            required(urlName),
            required("UNIFIED_FILE_THUMBNAIL_V99_MYSQL_USERNAME"),
            required("UNIFIED_FILE_THUMBNAIL_V99_MYSQL_PASSWORD")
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
            throw new IllegalStateException("Required integration value is missing");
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

    private record ThumbnailSeed(
        long projectId,
        long userId,
        long fileId,
        long revisionId,
        long sourceVersionId,
        long thumbnailObjectId,
        long previewArtifactId,
        String suffix
    ) {
    }

    private record MysqlFixture(String url, String username, String password) {

        DriverManagerDataSource dataSource() {
            return new DriverManagerDataSource(url, username, password);
        }

        JdbcTemplate jdbc() {
            return new JdbcTemplate(dataSource());
        }
    }
}
