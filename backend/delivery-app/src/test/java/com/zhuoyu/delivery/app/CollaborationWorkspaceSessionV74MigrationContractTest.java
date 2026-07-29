package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CollaborationWorkspaceSessionV74MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V74__collaboration_workspace_session_uniqueness.sql"
    );

    @Test
    void migrationAllowsOneWorkspacePerWebSessionAndProjectWithoutChangingV73() throws Exception {
        assertThat(MIGRATION).exists();

        String sql = Files.readString(MIGRATION);
        assertThat(sql)
            .contains("ALTER TABLE collab_workspace_sessions")
            .contains("ADD UNIQUE KEY uk_collab_workspace_sid_project")
            .contains("(web_session_id, project_id)");
        assertThat(sql)
            .doesNotContain("DROP TABLE")
            .doesNotContain("DELETE FROM")
            .doesNotContain("REPLACE INTO");
    }
}
