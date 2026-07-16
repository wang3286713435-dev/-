package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CollaborationWebFoundationMigrationContractTest {

    @Test
    void migrationAddsRestrictedCollaborationAccountTypeWithoutChangingExistingAccounts() throws Exception {
        Path migration = Path.of("src/main/resources/db/migration/V48__collaboration_web_foundation.sql");

        assertThat(migration).exists();
        String sql = Files.readString(migration);
        assertThat(sql)
            .contains("ADD COLUMN account_type VARCHAR(32) NOT NULL DEFAULT 'COMPANY'")
            .contains("CHECK (account_type IN ('COMPANY', 'COLLAB_EXTERNAL'))");
    }

    @Test
    void migrationPersistsProjectSpaceAndAllProjectSessionTokensAsHashes() throws Exception {
        String sql = Files.readString(
            Path.of("src/main/resources/db/migration/V48__collaboration_web_foundation.sql")
        );

        assertThat(sql)
            .contains("CREATE TABLE collab_project_spaces")
            .contains("CREATE TABLE collab_launch_tickets")
            .contains("CREATE TABLE collab_lobby_sessions")
            .contains("CREATE TABLE collab_workspace_sessions")
            .contains("CREATE TABLE collab_viewer_sessions")
            .contains("token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("UNIQUE KEY uk_collab_launch_token_hash")
            .contains("UNIQUE KEY uk_collab_lobby_token_hash")
            .contains("UNIQUE KEY uk_collab_workspace_token_hash");
        assertThat(sql).doesNotContain("token_plaintext");
    }

    @Test
    void migrationMakesTeamsRolesInvitationsAndAuditExplicitlyProjectScoped() throws Exception {
        String sql = Files.readString(
            Path.of("src/main/resources/db/migration/V48__collaboration_web_foundation.sql")
        );

        assertThat(sql)
            .contains("CREATE TABLE collab_units")
            .contains("CREATE TABLE collab_project_members")
            .contains("CREATE TABLE collab_roles")
            .contains("CREATE TABLE collab_role_permissions")
            .contains("CREATE TABLE collab_member_roles")
            .contains("CREATE TABLE collab_web_invitations")
            .contains("CREATE TABLE collab_audit_logs")
            .contains("UNIQUE KEY uk_collab_member_project_user (project_id, user_id)")
            .contains("UNIQUE KEY uk_collab_role_project_code (project_id, code)")
            .contains("UNIQUE KEY uk_collab_web_invitation_token_hash (token_hash)")
            .contains("auth_version BIGINT NOT NULL DEFAULT 1");
    }

    @Test
    void migrationStoresPepperedPhoneDigestAndOneUnambiguousScopePerAction() throws Exception {
        String sql = Files.readString(
            Path.of("src/main/resources/db/migration/V48__collaboration_web_foundation.sql")
        );

        assertThat(sql)
            .contains("phone_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("UNIQUE KEY uk_collab_role_permission (project_id, role_id, module_code, action_code)");
        assertThat(sql).doesNotContain(
            "UNIQUE KEY uk_collab_role_permission (project_id, role_id, module_code, action_code, data_scope)"
        );
    }

    @Test
    void migrationIndexesSessionCleanupAndStableProjectAuditPagination() throws Exception {
        String sql = Files.readString(
            Path.of("src/main/resources/db/migration/V48__collaboration_web_foundation.sql")
        );

        assertThat(sql)
            .contains("KEY idx_collab_launch_expiry (status, expires_at)")
            .contains("KEY idx_collab_lobby_expiry (status, expires_at)")
            .contains("KEY idx_collab_workspace_expiry (status, expires_at)")
            .contains("KEY idx_collab_viewer_expiry (status, expires_at)")
            .contains("KEY idx_collab_audit_project_id (project_id, id)");
    }
}
