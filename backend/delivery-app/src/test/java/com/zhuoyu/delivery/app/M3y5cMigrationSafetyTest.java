package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class M3y5cMigrationSafetyTest {

    private static final Path MIGRATION_DIR = Path.of("src/main/resources/db/migration");
    private static final Path V70 = MIGRATION_DIR.resolve(
        "V70__bim_lw_v2_publication_preparation.sql");
    private static final Path V71 = MIGRATION_DIR.resolve(
        "V71__m3y5c_object_primary_file_manager.sql");
    private static final String V70_SHA256 =
        "ec822eb9980c14cc9a4f7ca4ef119eb6a575b0ea263807371edea9c2a4d97f4e";

    @Test
    void v70RemainsByteIdenticalAndV71AddsOnlyObjectPrimaryFileManagerConstraints()
        throws Exception {
        assertThat(V70).exists();
        assertThat(sha256(Files.readAllBytes(V70))).isEqualTo(V70_SHA256);

        assertThat(V71).exists();
        assertThat(Files.readString(V71))
            .contains("ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0")
            .contains("cutover_generation BIGINT NOT NULL DEFAULT 0")
            .contains("legacy_readonly_enabled TINYINT NOT NULL DEFAULT 1")
            .contains("source_binding_row_version BIGINT NULL")
            .contains("source_snapshot_size_bytes BIGINT NULL")
            .contains("source_snapshot_mtime_millis BIGINT NULL")
            .contains("LEGACY_NAS_PINNED")
            .contains("data_file_copy_origins")
            .contains("fk_access_ticket_source_binding_scope")
            .contains("fk_file_copy_source_object_version")
            .doesNotContain("UPDATE data_project_storage_workspaces")
            .doesNotContain("UPDATE data_nas_directory_records")
            .doesNotContain("UPDATE data_file_resources SET");
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
