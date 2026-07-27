package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class LegacyNasPinnedDownloadTest {

    @TempDir
    Path tempDir;

    private JdbcTemplate jdbc;
    private StorageService storageService;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
            CREATE TABLE data_project_storage_workspaces (
                project_id BIGINT PRIMARY KEY,
                legacy_readonly_enabled TINYINT NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_asset_project_path_mappings (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                enabled TINYINT NOT NULL DEFAULT 1,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_file_source_bindings (
                id BIGINT PRIMARY KEY,
                file_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL,
                mapping_id BIGINT NOT NULL,
                source_locator VARCHAR(2048) NOT NULL,
                size_bytes BIGINT NOT NULL,
                source_mtime_millis BIGINT NOT NULL,
                source_state VARCHAR(32) NOT NULL,
                authority_mode VARCHAR(32) NOT NULL,
                row_version BIGINT NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_file_object_versions (
                id BIGINT PRIMARY KEY,
                file_id BIGINT NOT NULL,
                active TINYINT NOT NULL,
                storage_state VARCHAR(32) NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        storageService = new StorageService(
            new StorageProperties(),
            new NamedParameterJdbcTemplate(dataSource)
        );
    }

    @Test
    void pinsAndRechecksTheExactReadableNasSnapshot() throws Exception {
        Path source = tempDir.resolve("legacy.pdf");
        Files.writeString(source, "legacy-content");
        Files.setLastModifiedTime(source, FileTime.fromMillis(1_700_000_000_000L));
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        insertBinding(source, size, mtime);

        var snapshot = storageService.prepareLegacyNasDownload(503L, 41L);

        assertThat(snapshot.sourceBindingId()).isEqualTo(71L);
        assertThat(snapshot.sourceBindingRowVersion()).isEqualTo(9L);
        assertThat(snapshot.sizeBytes()).isEqualTo(size);
        assertThat(snapshot.sourceMtimeMillis()).isEqualTo(mtime);
        assertThat(snapshot.readDecision().storageStatus()).isEqualTo("NAS_ONLY");
        assertThat(snapshot.readDecision().readSource()).isEqualTo("LEGACY_NAS_READONLY");
        assertThat(snapshot.readDecision().objectReadable()).isFalse();

        var resource = storageService.openPinnedLegacyNas(
            503L, 41L, 71L, 9L, size, mtime, "legacy.pdf");
        assertThat(resource.resource().getInputStream().readAllBytes())
            .isEqualTo("legacy-content".getBytes());
        assertThat(resource.contentLength()).isEqualTo(size);
        assertThat(resource.readSource()).isEqualTo("LEGACY_NAS_READONLY");
    }

    @Test
    void rejectsAChangedSourceInsteadOfFollowingANewPathOrFileBody() throws Exception {
        Path source = tempDir.resolve("legacy.pdf");
        Files.writeString(source, "before");
        Files.setLastModifiedTime(source, FileTime.fromMillis(1_700_000_000_000L));
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        insertBinding(source, size, mtime);
        var snapshot = storageService.prepareLegacyNasDownload(503L, 41L);

        Files.writeString(source, "changed-body");

        assertThatThrownBy(() -> storageService.openPinnedLegacyNas(
            503L,
            41L,
            snapshot.sourceBindingId(),
            snapshot.sourceBindingRowVersion(),
            snapshot.sizeBytes(),
            snapshot.sourceMtimeMillis(),
            "legacy.pdf"
        )).isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("LEGACY_NAS_SOURCE_SNAPSHOT_CHANGED");
    }

    @Test
    void refusesNasFallbackWhenAnActiveObjectVersionExists() throws Exception {
        Path source = tempDir.resolve("legacy.pdf");
        Files.writeString(source, "legacy-content");
        insertBinding(
            source,
            Files.size(source),
            Files.getLastModifiedTime(source).toMillis()
        );
        jdbc.update("""
            INSERT INTO data_file_object_versions (id, file_id, active, storage_state, deleted)
            VALUES (91, 41, 1, 'OBJECT_REPAIR_REQUIRED', 0)
            """);

        assertThatThrownBy(() -> storageService.prepareLegacyNasDownload(503L, 41L))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("LEGACY_NAS_DOWNLOAD_NOT_ALLOWED");
    }

    private void insertBinding(Path source, long size, long mtime) {
        jdbc.update("""
            INSERT INTO data_project_storage_workspaces (
                project_id, legacy_readonly_enabled, deleted
            ) VALUES (503, 1, 0)
            """);
        jdbc.update("""
            INSERT INTO data_asset_project_path_mappings (
                id, project_id, enabled, deleted
            ) VALUES (61, 503, 1, 0)
            """);
        jdbc.update("""
            INSERT INTO data_file_source_bindings (
                id, file_id, project_id, mapping_id, source_locator,
                size_bytes, source_mtime_millis, source_state,
                authority_mode, row_version, deleted, delete_token
            ) VALUES (
                71, 41, 503, 61, ?, ?, ?, 'SOURCE_ACTIVE',
                'NAS_SOURCE', 9, 0, 0
            )
            """, source.toString(), size, mtime);
    }
}
