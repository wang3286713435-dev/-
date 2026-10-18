package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2V96ViewerBridgeMigrationContractTest {

    private static final Path V96 = Path.of(
        "src/main/resources/db/migration/V96__bim_lw_v2_viewer_bridge.sql"
    );

    @Test
    void freezesOneTimeLaunchesAndExactReadyViewerSessions() throws Exception {
        assertThat(V96).exists();
        String sql = Files.readString(V96);
        String normalized = sql.replaceAll("\\s+", " ");

        assertThat(sql)
            .contains("CREATE TABLE visualization_bim_lw_viewer_launches")
            .contains("CREATE TABLE visualization_bim_lw_viewer_sessions")
            .contains("CREATE TABLE visualization_bim_worker_binding_maintenance_events")
            .contains("ADD UNIQUE KEY uk_bim_lw_artifact_viewer_scope")
            .contains("launch_code_hash")
            .contains("session_handle_hash")
            .contains("source_object_version_id")
            .contains("artifact_set_id")
            .contains("pointer_epoch")
            .contains("account_auth_version")
            .contains("consumed_at")
            .contains("revoked_at")
            .contains("row_version")
            .contains("expected_row_version")
            .contains("idempotency_key");
        assertThat(normalized)
            .contains("UNIQUE KEY uk_bim_lw_viewer_launch_hash (launch_code_hash)")
            .contains("UNIQUE KEY uk_bim_lw_viewer_session_handle (session_handle_hash)")
            .contains("FOREIGN KEY ( project_id, model_id, file_id, revision_id, source_object_version_id, desired_profile, artifact_set_id, artifact_set_digest ) REFERENCES visualization_bim_lw_artifact_sets")
            .contains("FOREIGN KEY ( launch_id, user_id, account_auth_version, surface, project_id, model_id, file_id, revision_id, source_object_version_id, desired_profile, artifact_set_id, artifact_set_digest, pointer_epoch ) REFERENCES visualization_bim_lw_viewer_launches")
            .contains("status IN ('ACTIVE', 'CONSUMED', 'EXPIRED', 'REVOKED')")
            .contains("surface IN ('DATAHUB', 'COLLAB', 'MOBILE')");
        assertThat(sql.toLowerCase()).doesNotContain(
            "bucket",
            "object_key",
            "storage_uri",
            "nas_path",
            "access_key",
            "secret"
        );
    }
}
