package com.zhuoyu.delivery.core.user.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class EmployeeManagementRepositoryContractTest {

    private static final Path SOURCE = Path.of(
        "src/main/java/com/zhuoyu/delivery/core/user/repository/EmployeeManagementRepository.java"
    );

    @Test
    void manualProjectRoleReplacementCannotDeleteSystemSuperAdminGrants() throws Exception {
        String source = Files.readString(SOURCE);
        int methodStart = source.indexOf("public void replaceProjectRoles");
        int methodEnd = source.indexOf("public record EmployeeBaseRecord", methodStart);

        assertThat(methodStart).isGreaterThanOrEqualTo(0);
        assertThat(methodEnd).isGreaterThan(methodStart);
        assertThat(source.substring(methodStart, methodEnd))
            .contains("grant_source = 'MANUAL'");
    }
}
