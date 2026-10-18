package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ProjectDisplayIdentityV87MigrationContractTest {

    private static final Path V87 = Path.of(
        "src/main/resources/db/migration/V87__project_display_identity.sql"
    );

    @Test
    void v87AddsReusableDisplaySequencesWithoutChangingTechnicalProjectIds() throws Exception {
        assertThat(V87).exists();
        String sql = Files.readString(V87);

        assertThat(sql)
            .contains("project_sequence_no")
            .contains("project_code_prefix")
            .contains("active_project_sequence_no")
            .contains("active_project_id")
            .contains("active_sequence_no")
            .contains("uk_core_project_sequence_assignment_active_project")
            .contains("uk_core_project_sequence_assignment_active_sequence")
            .contains("ROW_NUMBER() OVER (ORDER BY created_at, id)")
            .contains("core_project_sequence_assignments")
            .contains("CORE_PROJECT_IDENTITY_MANAGE")
            .contains("'PROJECT_OWNER', 'PROJECT_ADMIN'")
            .doesNotContain("UPDATE core_projects SET id")
            .doesNotContain("AUTO_INCREMENT = 1");
    }
}
