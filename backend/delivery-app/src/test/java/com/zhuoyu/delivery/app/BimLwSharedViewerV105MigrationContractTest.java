package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwSharedViewerV105MigrationContractTest {

    private static final Path V105 = Path.of(
        "src/main/resources/db/migration/V105__bim_lw_shared_viewer_public_preview.sql"
    );

    @Test
    void addsFixedVersionSharesHashedSessionsAndInteractiveProjection() throws Exception {
        assertThat(V105).exists();
        String sql = Files.readString(V105);
        assertThat(sql)
            .contains("visualization_bim_lw_preview_shares")
            .contains("visualization_bim_lw_public_viewer_sessions")
            .contains("share_token_hash")
            .contains("session_token_hash")
            .contains("artifact_set_id")
            .contains("source_object_version_id")
            .contains("active_target_key")
            .contains("parent_component_local_id")
            .contains("bounds_min_x")
            .contains("bounds_max_z")
            .contains("INTERACTIVE_READY")
            .doesNotContain("share_token VARCHAR")
            .doesNotContain("session_token VARCHAR")
            .doesNotContain("properties_json")
            .doesNotContain("INSERT IGNORE")
            .doesNotContain("FOREIGN_KEY_CHECKS = 0");
    }
}
