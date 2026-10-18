package com.zhuoyu.delivery.mobile.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.mobile.api.MobileDtos.CreateRegistrationRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileProjectDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.ProjectEntryDto;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class MobileApiContractTest {

    @Test
    void exposesNamedSchemasMatchingTheSharedMiniappContract() {
        var registration = new CreateRegistrationRequest("secret", "张三", null, null, "password123");
        var project = new MobileProjectDto(7L, "P-7", "项目七", List.of("PROJECT_ADMIN"), List.of("FILE_READ"));
        var entry = new ProjectEntryDto(
            project.projectId(), project.projectCode(), project.projectName(),
            project.roleCodes(), project.permissions(), Instant.parse("2026-07-20T05:00:00Z")
        );

        assertThat(registration.registrationToken()).isEqualTo("secret");
        assertThat(project.roleCodes()).containsExactly("PROJECT_ADMIN");
        assertThat(entry.enteredAt()).isNotNull();
        assertThat(AuthState.values()).extracting(Enum::name).contains("AUTHENTICATED", "APPROVAL_PENDING");
        assertThat(RegistrationState.values()).extracting(Enum::name).containsExactly("PENDING", "APPROVED", "REJECTED");
    }
}
