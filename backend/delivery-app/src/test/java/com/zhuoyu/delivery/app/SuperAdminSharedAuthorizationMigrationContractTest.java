package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SuperAdminSharedAuthorizationMigrationContractTest {

    private static final Path V65 = Path.of(
        "src/main/resources/db/migration/V65__shared_super_admin_authorization.sql"
    );

    @Test
    void v65PersistsSystemRolesGrantSourcesAndSessionAuthVersions() throws Exception {
        assertThat(V65).exists();
        assertThat(Files.readString(V65))
            .contains("core_system_roles")
            .contains("core_user_system_roles")
            .contains("SUPER_ADMIN")
            .contains("auth_version BIGINT NOT NULL DEFAULT 1")
            .contains("grant_source VARCHAR(32) NOT NULL DEFAULT 'MANUAL'")
            .contains("SYSTEM_SUPER_ADMIN")
            .contains("user_auth_version BIGINT NOT NULL DEFAULT 1");
    }
}
