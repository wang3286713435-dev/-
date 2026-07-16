package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CollaborationIdentityMigrationContractTest {

    @Test
    void migrationCreatesDurableIdentityBindingsAndOneTimeInvitations() throws Exception {
        Path migration = Path.of("src/main/resources/db/migration/V46__collaboration_identity.sql");

        assertThat(migration).exists();
        String sql = Files.readString(migration);
        assertThat(sql)
            .contains("CREATE TABLE collab_provider_identity_bindings")
            .contains("CREATE TABLE collab_project_invitations")
            .contains("UNIQUE KEY uk_collab_identity_provider_subject")
            .contains("UNIQUE KEY uk_collab_invitation_token_hash")
            .contains("provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("tenant_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("phone_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("consumed_subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL");
        assertThat(sql).doesNotContain("phone_number");
    }
}
