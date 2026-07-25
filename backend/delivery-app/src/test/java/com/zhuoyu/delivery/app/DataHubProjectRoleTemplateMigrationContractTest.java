package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class DataHubProjectRoleTemplateMigrationContractTest {

    private static final Path V66 = Path.of(
        "src/main/resources/db/migration/V66__datahub_global_project_role_templates.sql"
    );

    @Test
    void v66AddsReusableTemplatesAliasesAndDataScopesWithoutRewritingAssignments() throws Exception {
        assertThat(V66).exists();
        String sql = Files.readString(V66);

        assertThat(sql)
            .contains("description VARCHAR(255)")
            .contains("template_type VARCHAR(32) NOT NULL DEFAULT 'LEGACY'")
            .contains("template_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE'")
            .contains("is_protected TINYINT NOT NULL DEFAULT 0")
            .contains("sort_order INT NOT NULL DEFAULT 0")
            .contains("data_scope VARCHAR(32) NOT NULL DEFAULT 'PROJECT'")
            .contains("core_role_aliases")
            .contains("PROJECT_OWNER")
            .contains("BIM_LEAD")
            .contains("DELIVERY_MEMBER")
            .contains("PARTICIPANT")
            .contains("OBSERVER")
            .contains("PROJECT_ADMIN', 'PROJECT_OWNER")
            .contains("DELIVERY_ENGINEER', 'DELIVERY_MEMBER")
            .contains("PROJECT_VIEWER', 'OBSERVER")
            .contains("DOCUMENT_CONTROLLER', 'DELIVERY_MEMBER");

        assertThat(sql)
            .doesNotContain("UPDATE core_user_project_roles")
            .doesNotContain("DELETE FROM core_user_project_roles")
            .doesNotContain("DELETE upr");
    }
}
