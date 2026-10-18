package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ResumableFileUploadV88MigrationContractTest {

    private static final Path V88 = Path.of(
        "src/main/resources/db/migration/V88__resumable_file_upload_ledger.sql"
    );

    @Test
    void v88AddsAResumableUploadLedgerWithoutAddingAnotherFileOrObjectMaster() throws Exception {
        assertThat(V88).exists();
        String sql = Files.readString(V88);

        assertThat(sql)
            .contains("CREATE TABLE data_file_upload_sessions")
            .contains("CREATE TABLE data_file_upload_entries")
            .contains("CREATE TABLE data_file_upload_parts")
            .contains("CREATE TABLE data_file_upload_cleanup_tasks")
            .contains("UNIQUE KEY uk_file_upload_session_idempotency")
            .contains("UNIQUE KEY uk_file_upload_entry_ordinal")
            .contains("UNIQUE KEY uk_file_upload_part_number")
            .contains("UNIQUE KEY uk_file_upload_cleanup_storage_object")
            .contains("FOREIGN KEY (project_id) REFERENCES core_projects (id)")
            .contains("FOREIGN KEY (user_id) REFERENCES core_users (id)")
            .contains("FOREIGN KEY (target_directory_id) REFERENCES data_nas_directory_records (id)")
            .contains("FOREIGN KEY (staging_storage_object_id) REFERENCES data_storage_objects (id)")
            .contains("FOREIGN KEY (target_file_id) REFERENCES data_file_resources (id)")
            .contains("FOREIGN KEY (target_revision_id) REFERENCES data_file_revisions (id)")
            .contains("FOREIGN KEY (target_object_version_id) REFERENCES data_file_object_versions (id)")
            .contains("CHECK (declared_size_bytes > 0)")
            .contains("CHECK (part_number > 0)")
            .contains("CHECK (state IN ('PREPARED', 'WAITING_FOR_CONFLICT', 'UPLOADING', 'RETRYING',")
            .contains("'VERIFYING', 'SCANNING', 'COMMITTING', 'AVAILABLE', 'SKIPPED', 'FAILED',")
            .contains("'CANCELLED', 'EXPIRED'))")
            .contains("CHECK (status IN ('PREPARED', 'UPLOADING', 'PAUSED', 'CANCELLED', 'EXPIRED'))")
            .doesNotContain("CREATE TABLE data_file_resources")
            .doesNotContain("CREATE TABLE data_storage_objects")
            .doesNotContain("nas_path");
    }
}
