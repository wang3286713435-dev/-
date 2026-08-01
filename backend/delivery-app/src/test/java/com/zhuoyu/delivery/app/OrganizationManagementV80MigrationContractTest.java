package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class OrganizationManagementV80MigrationContractTest {

    private static final Path V80 = Path.of(
        "src/main/resources/db/migration/V80__organization_management_role_concurrency.sql"
    );

    @Test
    void v80AddsOnlyTheOrganizationManagementConcurrencyFence() throws Exception {
        assertThat(V80).exists();
        String sql = Files.readString(V80);

        assertThat(sql)
            .contains("ALTER TABLE core_organization_unit_system_roles")
            .contains("row_version BIGINT NOT NULL DEFAULT 1")
            .contains("chk_core_org_system_role_row_version")
            .doesNotContain("core_user_project_roles")
            .doesNotContain("core_user_permission_denials")
            .doesNotContain("core_user_project_denials");
    }
}
