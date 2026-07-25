package com.zhuoyu.delivery.core.systemrole.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SystemRoleRepositoryContractTest {

    private static final Path SOURCE = Path.of(
        "src/main/java/com/zhuoyu/delivery/core/systemrole/repository/SystemRoleRepository.java"
    );

    @Test
    void lastSuperAdminCheckLocksActiveAssignmentsBeforeRevocation() throws Exception {
        String source = Files.readString(SOURCE);
        int methodStart = source.indexOf("public int countActiveRole");
        int methodEnd = source.indexOf("public boolean isActiveCompanyUser", methodStart);

        assertThat(methodStart).isGreaterThanOrEqualTo(0);
        assertThat(methodEnd).isGreaterThan(methodStart);
        assertThat(source.substring(methodStart, methodEnd))
            .contains("FOR UPDATE");
    }

    @Test
    void projectRoleChangesAlsoInvalidateCollaborationMemberVersion() throws Exception {
        String source = Files.readString(SOURCE);
        int methodStart = source.indexOf("public void bumpUserAuthVersionAndRevokeMobileSessions");
        int methodEnd = source.indexOf("private void grantProjectAdminToUserForAllActiveProjects", methodStart);

        assertThat(methodStart).isGreaterThanOrEqualTo(0);
        assertThat(methodEnd).isGreaterThan(methodStart);
        assertThat(source.substring(methodStart, methodEnd))
            .contains("UPDATE collab_project_members")
            .contains("auth_version = auth_version + 1");
    }
}
