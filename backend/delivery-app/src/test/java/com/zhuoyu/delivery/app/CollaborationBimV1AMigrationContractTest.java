package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CollaborationBimV1AMigrationContractTest {

    private static final Path MIGRATION_DIR = Path.of("src/main/resources/db/migration");

    @Test
    void versionsAreAllocatedAfterMiniappAndM3y5aWithoutOverlap() {
        assertThat(MIGRATION_DIR.resolve("V52__miniapp_v1_mobile_foundation.sql")).exists();
        assertThat(MIGRATION_DIR.resolve("V53__miniapp_upload_hardening.sql")).exists();
        assertThat(MIGRATION_DIR.resolve("V54__miniapp_bim_source_object_version.sql")).exists();
        assertThat(MIGRATION_DIR.resolve("V55__m3y5a_object_primary_logical_directory.sql")).exists();
        assertThat(MIGRATION_DIR.resolve("V56__collaboration_bim_v1a_expand.sql")).exists();
        assertThat(MIGRATION_DIR.resolve("V57__collaboration_bim_v1a_backfill.sql")).exists();
        assertThat(MIGRATION_DIR.resolve("V58__collaboration_bim_v1a_constraints.sql")).exists();
    }

    @Test
    void expandAddsProjectScopedRevisionUploadAndAccessLedgers() throws Exception {
        String sql = read("V56__collaboration_bim_v1a_expand.sql");

        assertThat(sql)
            .contains("CREATE TABLE data_file_revisions")
            .contains("CREATE TABLE data_file_revision_objects")
            .contains("CREATE TABLE collab_model_upload_sessions")
            .contains("CREATE TABLE collab_asset_access_sessions")
            .contains("uk_collab_workspace_principal")
            .contains("source_revision_id BIGINT NULL")
            .contains("row_version BIGINT NOT NULL DEFAULT 0");
        assertThat(sql)
            .doesNotContain("storage_uri")
            .doesNotContain("object_key")
            .doesNotContain("token_plaintext");
    }

    @Test
    void backfillOnlyCreatesProvenNonModelV1AndReconcilesExactAssetRoles() throws Exception {
        String sql = read("V57__collaboration_bim_v1a_backfill.sql");

        assertThat(sql)
            .contains("f.file_kind <> 'MODEL'")
            .contains("NOT EXISTS (\n      SELECT 1\n      FROM data_model_integrations m")
            .contains("LEGACY:PROVEN-V1:")
            .contains("r.code = 'PARTICIPANT'")
            .contains("'FILE', 'PREVIEW'")
            .contains("'BIM', 'UPLOAD_VERSION'")
            .contains("'BUSINESS', 'EDIT'")
            .contains("r.code = 'EXTERNAL_PARTICIPANT'");
    }

    @Test
    void constraintsBindEveryRevisionAndTreeReferenceToItsProject() throws Exception {
        String sql = read("V58__collaboration_bim_v1a_constraints.sql");

        assertThat(sql)
            .contains("fk_data_model_project_file")
            .contains("fk_data_model_project_section")
            .contains("fk_data_model_published_revision")
            .contains("fk_data_file_current_revision")
            .contains("fk_vlj_source_revision")
            .contains("fk_conversion_source_revision")
            .contains("fk_collab_viewer_job_revision")
            .contains("fk_collab_workspace_principal");
    }

    private static String read(String fileName) throws Exception {
        return Files.readString(MIGRATION_DIR.resolve(fileName));
    }
}
