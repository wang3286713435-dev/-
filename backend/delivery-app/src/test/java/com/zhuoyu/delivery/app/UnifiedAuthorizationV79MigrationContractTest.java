package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class UnifiedAuthorizationV79MigrationContractTest {

    private static final Path V79 = Path.of(
        "src/main/resources/db/migration/V79__unified_authorization_inheritance_and_denials.sql"
    );

    @Test
    void v79AddsManagementInheritanceAndDenyOnlyExceptions() throws Exception {
        assertThat(V79).exists();
        String sql = Files.readString(V79);

        assertThat(sql)
            .contains("COMPANY_MANAGEMENT")
            .contains("CREATE TABLE core_organization_unit_system_roles")
            .contains("CREATE TABLE core_user_permission_denials")
            .contains("CREATE TABLE core_user_project_denials")
            .contains("organization_unit_id BIGINT NOT NULL")
            .contains("permission_id BIGINT NOT NULL")
            .contains("project_id BIGINT NULL")
            .contains("project_scope_id BIGINT")
            .contains("reason VARCHAR(512) NOT NULL")
            .contains("revoked_at TIMESTAMP(6) NULL")
            .contains("revoked_by BIGINT NULL")
            .contains("UNIQUE KEY uk_core_org_system_role")
            .contains("UNIQUE KEY uk_core_user_permission_denial")
            .contains("UNIQUE KEY uk_core_user_project_denial");

        assertThat(sql)
            .doesNotContain("UPDATE core_user_project_roles")
            .doesNotContain("DELETE FROM core_user_project_roles")
            .doesNotContain("INSERT INTO core_user_project_roles");
    }
}
