package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CollaborationGateARolePermissionV75MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V75__collaboration_gate_a_role_permissions.sql"
    );

    @Test
    void migrationGrantsOnlyGateAEntryAndTeamViewToEveryActiveProjectRoleTemplate() throws Exception {
        assertThat(MIGRATION).exists();

        String sql = Files.readString(MIGRATION);
        assertThat(sql)
            .contains("INSERT INTO core_role_permissions")
            .contains("role.template_status = 'ACTIVE'")
            .contains("role.deleted = 0")
            .contains("permission.deleted = 0")
            .contains("'COLLAB:ENTER:PROJECT'")
            .contains("'TEAM:VIEW:PROJECT'")
            .contains("'PROJECT'")
            .contains("ON DUPLICATE KEY UPDATE")
            .contains("data_scope = VALUES(data_scope)")
            .contains("deleted = 0");

        assertThat(sql)
            .doesNotContain("'TEAM:MANAGE:PROJECT'")
            .doesNotContain("'COLLAB_AUDIT:VIEW:PROJECT'")
            .doesNotContain("core_user_project_roles");
    }
}
