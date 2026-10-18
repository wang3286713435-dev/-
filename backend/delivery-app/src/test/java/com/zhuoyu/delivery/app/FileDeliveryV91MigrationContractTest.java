package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class FileDeliveryV91MigrationContractTest {

    private static final Path V91 = Path.of(
        "src/main/resources/db/migration/V91__file_delivery_cache_and_share_ledger.sql"
    );

    @Test
    void v91AddsOneFixedRevisionCacheAndShareLedger() throws Exception {
        assertThat(V91).exists();
        String sql = Files.readString(V91);

        assertThat(sql)
            .contains("CREATE TABLE data_file_delivery_cache_control")
            .contains("chk_file_delivery_cache_control_singleton")
            .contains("CREATE TABLE data_file_delivery_cache_entries")
            .contains("CREATE TABLE data_file_delivery_cache_attempts")
            .contains("CREATE TABLE data_file_delivery_cache_parts")
            .contains("CREATE TABLE data_file_share_grants")
            .contains("CREATE TABLE data_file_share_code_attempts")
            .contains("CREATE TABLE data_file_share_access_sessions")
            .contains("CREATE TABLE data_file_share_download_sessions")
            .contains("CREATE TABLE data_file_delivery_usage_daily")
            .contains("UNIQUE KEY uk_file_delivery_cache_source")
            .contains("project_id, file_id, revision_id, source_checksum")
            .contains("UNIQUE KEY uk_file_delivery_attempt_active")
            .contains("lease_epoch BIGINT NOT NULL DEFAULT 0")
            .contains("fencing_token CHAR(64)")
            .contains("retry_count INT NOT NULL DEFAULT 0")
            .contains("next_attempt_at TIMESTAMP NULL")
            .contains("UNIQUE KEY uk_file_share_public_digest")
            .contains("opaque_file_id VARCHAR(255)")
            .contains("opaque_revision_id VARCHAR(255)")
            .contains("requested_by BIGINT NOT NULL")
            .contains("UNIQUE KEY uk_file_share_code_risk")
            .contains("UNIQUE KEY uk_file_share_download_count_key")
            .contains("CHECK (used_downloads >= 0 AND used_downloads <= max_downloads)")
            .contains("FOREIGN KEY (project_id, file_id, revision_id)")
            .contains("REFERENCES data_file_revisions (project_id, file_id, id)")
            .contains("FOREIGN KEY (file_id, source_object_version_id)")
            .contains("REFERENCES data_file_object_versions (file_id, id)")
            .doesNotContain("CREATE TABLE data_file_resources")
            .doesNotContain("CREATE TABLE data_storage_objects")
            .doesNotContain("plaintext_code")
            .doesNotContain("signed_url")
            .doesNotContain("nas_path");
    }
}
