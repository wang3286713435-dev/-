package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class CollaborationUnifiedWebSessionV73MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V73__collaboration_unified_web_sessions.sql"
    );

    @Test
    void migrationCreatesHashedRevocableWebSessionsAndMultiTabCsrfNonces() throws Exception {
        assertThat(MIGRATION).exists();

        String sql = Files.readString(MIGRATION);
        assertThat(sql)
            .contains("CREATE TABLE core_user_web_sessions")
            .contains("session_id CHAR(43) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY")
            .contains("refresh_token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("account_auth_version BIGINT NOT NULL")
            .contains("CREATE TABLE core_user_web_session_csrf_nonces")
            .contains("nonce_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("UNIQUE KEY uk_core_web_csrf_nonce_hash (nonce_hash)")
            .contains("FOREIGN KEY (session_id) REFERENCES core_user_web_sessions (session_id)");
        assertThat(sql)
            .doesNotContain("refresh_token_plaintext")
            .doesNotContain("csrf_nonce_plaintext");
    }

    @Test
    void migrationBindsNewCollaborationCredentialsAndInvalidatesLegacyCredentials() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("ALTER TABLE collab_launch_tickets")
            .contains("ALTER TABLE collab_lobby_sessions")
            .contains("ALTER TABLE collab_workspace_sessions")
            .contains("web_session_id CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("account_auth_version BIGINT NULL")
            .contains("audience VARCHAR(32) NULL")
            .contains("UPDATE collab_launch_tickets")
            .contains("SET status = 'REVOKED'")
            .contains("WHERE status = 'ISSUED'")
            .contains("UPDATE collab_lobby_sessions")
            .contains("UPDATE collab_workspace_sessions")
            .contains("UPDATE collab_viewer_sessions")
            .contains("UPDATE collab_asset_access_sessions")
            .contains("WHERE status = 'ACTIVE'");
    }

    @Test
    void migrationRegistersEveryGateActionInTheDataHubPermissionCatalog() throws Exception {
        String sql = Files.readString(MIGRATION);
        List<String> permissionCodes = List.of(
            "COLLAB:ENTER:PROJECT",
            "TEAM:VIEW:PROJECT",
            "TEAM:MANAGE:PROJECT",
            "CHAT:VIEW:PROJECT",
            "CHAT:SEND:PROJECT",
            "CHAT:MENTION:PROJECT",
            "FILE:LIST:PROJECT",
            "FILE:VIEW:PROJECT",
            "FILE:DOWNLOAD:PROJECT",
            "FILE:SHARE:PROJECT",
            "BIM:LIST:PROJECT",
            "BIM:VIEW_METADATA:PROJECT",
            "BIM:SHARE:PROJECT",
            "DRAWING:VIEW:PROJECT",
            "DRAWING:DOWNLOAD:PROJECT",
            "BIM:VIEW_LIGHTWEIGHT:PROJECT",
            "BIM:DOWNLOAD_IFC:PROJECT",
            "BIM:DOWNLOAD_RVT:PROJECT",
            "COLLAB_AUDIT:VIEW:PROJECT"
        );

        assertThat(sql)
            .contains("INSERT INTO core_permissions (code, name, module_code)")
            .contains("ON DUPLICATE KEY UPDATE")
            .contains("deleted = 0");
        assertThat(permissionCodes).allSatisfy(code -> assertThat(sql).contains("'" + code + "'"));
    }

    @Test
    void migrationAbortsLegacyModelUploadsThatCouldOutliveTheOldWorkspace() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("UPDATE collab_model_upload_sessions")
            .contains("SET status = 'ABORTED'")
            .contains("aborted_at = COALESCE(aborted_at, CURRENT_TIMESTAMP)")
            .contains("WHERE status IN ('PREPARED', 'UPLOADED')");
    }
}
