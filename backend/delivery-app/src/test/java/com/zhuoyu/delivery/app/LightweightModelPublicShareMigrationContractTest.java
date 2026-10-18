package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class LightweightModelPublicShareMigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V72__lightweight_model_public_share.sql");

    @Test
    void freezesPermissionAndOpaqueShareLedgersWithoutPhysicalLocations() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("VISUALIZATION_LIGHTWEIGHT_SHARE")
            .contains("'visualization'")
            .contains("'PROJECT_OWNER', 'BIM_LEAD', 'PROJECT_ADMIN'")
            .contains("CREATE TABLE visualization_model_shares")
            .contains("CREATE TABLE visualization_model_share_sessions")
            .contains("secret_hash CHAR(64)")
            .contains("session_hash CHAR(64)")
            .contains("source_object_version_id BIGINT NOT NULL")
            .contains("target_fingerprint CHAR(64)")
            .contains("active_target_fingerprint")
            .contains("BIM_LW_ARTIFACT_SET")
            .doesNotContain("bucket")
            .doesNotContain("object_key")
            .doesNotContain("storage_uri")
            .doesNotContain("nas_path");
    }

    @Test
    void bindsShareToExactFileRevisionObjectAndCreator() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("FOREIGN KEY (project_id, file_id) REFERENCES data_file_resources")
            .contains("FOREIGN KEY (project_id, file_id, revision_id)")
            .contains("FOREIGN KEY (file_id, source_object_version_id)")
            .contains("FOREIGN KEY (created_by) REFERENCES core_users")
            .contains("creator_auth_version BIGINT NOT NULL")
            .contains("UNIQUE KEY uk_model_share_active_target");
    }
}
