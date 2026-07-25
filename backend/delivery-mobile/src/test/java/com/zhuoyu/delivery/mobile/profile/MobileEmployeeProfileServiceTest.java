package com.zhuoyu.delivery.mobile.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.user.application.CurrentUserApplicationService;
import com.zhuoyu.delivery.core.user.dto.CurrentUserResponse;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MobileEmployeeProfileServiceTest {

    @Mock
    private CurrentUserApplicationService currentUsers;

    @Mock
    private MobileEmployeeProfileStore profiles;

    private MobileEmployeeProfileService service;

    @BeforeEach
    void setUp() {
        service = new MobileEmployeeProfileService(currentUsers, profiles);
    }

    @Test
    void profileExposesPersistedSystemRoleCodes() {
        Instant lastLoginAt = Instant.parse("2026-07-25T00:00:00Z");
        when(currentUsers.getCurrentUser(9L, null)).thenReturn(new CurrentUserResponse(
            9L,
            "employee",
            "员工",
            "13800000000",
            "交付部",
            lastLoginAt,
            null,
            List.of(),
            List.of("FILE:VIEW"),
            List.of(),
            List.of("SUPER_ADMIN")
        ));
        when(profiles.findActiveCompanyUser(9L)).thenReturn(Optional.of(
            new MobileEmployeeProfileStore.ProfileRecord(
                "同事",
                null,
                null,
                3L,
                4L,
                "项目经理"
            )
        ));

        var result = service.get(9L, null);

        assertThat(result.systemRoleCodes()).containsExactly("SUPER_ADMIN");
        assertThat(result.permissions()).containsExactly("FILE:VIEW");
        assertThat(result.lastLoginAt()).isEqualTo(lastLoginAt);
    }
}
