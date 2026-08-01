package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ProjectRoleTemplateV81MigrationContractTest {

    private static final Path V81 = Path.of(
        "src/main/resources/db/migration/V81__project_role_template_concurrency.sql"
    );

    @Test
    void v81AddsOnlyTheProjectRoleTemplateConcurrencyFence() throws Exception {
        assertThat(V81).exists();
        String sql = Files.readString(V81);

        assertThat(sql)
            .contains("ALTER TABLE core_roles")
            .contains("row_version BIGINT NOT NULL DEFAULT 1")
            .contains("chk_core_roles_row_version")
            .doesNotContain("core_user_project_roles")
            .doesNotContain("core_role_permissions");
    }
}
