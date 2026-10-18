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
    void lastSuperAdminCheckUsesConsistentReadUnderTheMutationMutex() throws Exception {
        String source = Files.readString(SOURCE);
        int methodStart = source.indexOf("public int countActiveRole");
        int methodEnd = source.indexOf("public boolean isActiveCompanyUser", methodStart);

        assertThat(methodStart).isGreaterThanOrEqualTo(0);
        assertThat(methodEnd).isGreaterThan(methodStart);
        assertThat(source.substring(methodStart, methodEnd))
            .doesNotContain("FOR SHARE", "FOR UPDATE");
    }

    @Test
    void systemRoleRepositoryDoesNotOwnCrossSystemSessionRevocation() throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .doesNotContain("bumpUserAuthVersionAndRevokeMobileSessions")
            .doesNotContain("UPDATE core_user_web_sessions")
            .doesNotContain("UPDATE mobile_device_sessions")
            .doesNotContain("UPDATE collab_workspace_sessions");
    }

    @Test
    void managementRoleLookupCombinesDirectAndDepartmentAssignments() throws Exception {
        String source = Files.readString(SOURCE);
        int methodStart = source.indexOf("public boolean hasEffectiveRole");
        int methodEnd = source.indexOf("public int countActiveRole", methodStart);

        assertThat(methodStart).isGreaterThanOrEqualTo(0);
        assertThat(methodEnd).isGreaterThan(methodStart);
        assertThat(source.substring(methodStart, methodEnd))
            .contains("core_user_system_roles")
            .contains("core_organization_unit_system_roles")
            .contains("organization_unit_id")
            .doesNotContain("ORDER BY role.code");
    }
}
