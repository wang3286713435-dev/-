package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ResumableFileUploadV89PermissionMigrationContractTest {

    private static final Path V89 = Path.of(
        "src/main/resources/db/migration/V89__resumable_file_upload_permissions.sql"
    );

    @Test
    void v89MakesCreateAndOverwriteSeparatelyAssignableFileActions() throws Exception {
        assertThat(V89).exists();
        String sql = Files.readString(V89);

        assertThat(sql)
            .contains("FILE:UPLOAD")
            .contains("FILE:UPLOAD_VERSION")
            .contains("DATA_STEWARD_FILE_MANAGE")
            .contains("data_scope")
            .contains("INSERT INTO core_role_permissions")
            .doesNotContain("UPDATE core_user_project_roles")
            .doesNotContain("DELETE FROM core_user_project_roles");
    }
}
