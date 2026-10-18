package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class UnifiedFileCommandV90PermissionMigrationContractTest {

    private static final Path V90 = Path.of(
        "src/main/resources/db/migration/V90__unified_file_command_permissions.sql"
    );

    @Test
    void v90MakesEveryFileManagerCommandSeparatelyAssignable() throws Exception {
        assertThat(V90).exists();
        String sql = Files.readString(V90);

        assertThat(sql)
            .contains("FILE:CREATE_DIR")
            .contains("FILE:COPY")
            .contains("FILE:MOVE")
            .contains("FILE:RENAME")
            .contains("FILE:SWITCH_CURRENT")
            .contains("FILE:TRASH")
            .contains("FILE:RESTORE")
            .contains("FILE:ZIP")
            .contains("DATA_STEWARD_FILE_MANAGE")
            .contains("INSERT INTO core_role_permissions")
            .doesNotContain("UPDATE core_user_project_roles")
            .doesNotContain("DELETE FROM core_user_project_roles");
    }
}
