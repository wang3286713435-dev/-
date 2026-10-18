package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class UnifiedFileThumbnailV99MigrationContractTest {

    @Test
    void freezes_exact_thumbnail_and_short_lived_ticket_ledgers() throws Exception {
        String sql;
        try (var input = getClass().getResourceAsStream(
            "/db/migration/V99__unified_file_versioned_thumbnails.sql"
        )) {
            assertThat(input).isNotNull();
            sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(sql)
            .contains("CREATE TABLE data_file_thumbnail_bindings")
            .contains("project_id, file_id, revision_id, current_token")
            .contains("status = 'SUPERSEDED' AND current_token IS NULL")
            .contains("source_object_version_id")
            .contains("thumbnail_storage_object_id")
            .contains("source_type IN ('BIM_LIGHTWEIGHT', 'FILE_PREVIEW')")
            .contains("CREATE TABLE data_file_thumbnail_access_tickets")
            .contains("handle_hash CHAR(64)")
            .contains("binding_row_version")
            .contains("surface IN ('COLLAB', 'MOBILE')")
            .contains("status IN ('ACTIVE', 'EXPIRED', 'REVOKED')")
            .doesNotContain("bucket", "object_key", "nas_path", "storage_uri");
    }
}
