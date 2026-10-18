package com.zhuoyu.delivery.core.organization.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.organization.repository.OrganizationAuthorizationRepository;
import com.zhuoyu.delivery.core.organization.repository.OrganizationAuthorizationRepository.OrganizationUnitRecord;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class OrganizationAuthorizationApplicationServiceTest {

    @Mock
    private OrganizationAuthorizationRepository repository;
    @Mock
    private SystemRoleApplicationService systemRoles;
    @Mock
    private AuditLogApplicationService audit;

    private OrganizationAuthorizationApplicationService service;

    @BeforeEach
    void setUp() {
        service = new OrganizationAuthorizationApplicationService(
            repository,
            systemRoles,
            audit
        );
    }

    @Test
    void previewBindsTheManagementFlagAndCurrentDepartmentVersion() {
        when(repository.findOrganizationUnit(12L)).thenReturn(java.util.Optional.of(
            new OrganizationUnitRecord(
                12L,
                "DELIVERY",
                "数字交付部",
                "ACTIVE",
                3,
                false,
                4L
            )
        ));
        when(repository.findDirectActiveMemberUserIds(12L)).thenReturn(List.of(7L, 8L, 9L));

        PreparedOrganizationManagementChange prepared = service.prepare(
            1L,
            12L,
            true
        );

        assertThat(prepared.organizationUnitId()).isEqualTo(12L);
        assertThat(prepared.targetVersion()).isEqualTo(4L);
        assertThat(prepared.managementEnabled()).isTrue();
        assertThat(prepared.affectedUserIds()).containsExactly(7L, 8L, 9L);
        assertThat(prepared.summary().targetType()).isEqualTo("ORGANIZATION_UNIT");
        assertThat(prepared.summary().affectedUserCount()).isEqualTo(3);
        verify(systemRoles).requireSuperAdmin(1L);
    }

    @Test
    void commitRejectsAStaleDepartmentRoleVersionWithoutWriting() {
        PreparedOrganizationManagementChange prepared = preparedChange(4L);
        when(repository.lockOrganizationUnit(12L)).thenReturn(java.util.Optional.of(
            new OrganizationUnitRecord(
                12L,
                "DELIVERY",
                "数字交付部",
                "ACTIVE",
                3,
                true,
                5L
            )
        ));

        assertThatThrownBy(() -> service.apply(1L, prepared, 4L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_AUTHORIZATION_VERSION_CONFLICT");

        verify(repository, never()).setCompanyManagementRole(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyBoolean(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong()
        );
    }

    @Test
    void commitRevokesAllAffectedUsersAfterTheRoleBindingChanges() {
        PreparedOrganizationManagementChange prepared = preparedChange(4L);
        when(repository.lockOrganizationUnit(12L)).thenReturn(java.util.Optional.of(
            new OrganizationUnitRecord(
                12L,
                "DELIVERY",
                "数字交付部",
                "ACTIVE",
                2,
                false,
                4L
            )
        ));
        when(repository.findDirectActiveMemberUserIds(12L)).thenReturn(List.of(8L, 10L));
        when(repository.setCompanyManagementRole(12L, true, 4L, 1L)).thenReturn(true);
        when(repository.findOrganizationUnit(12L)).thenReturn(
            java.util.Optional.of(new OrganizationUnitRecord(
                12L,
                "DELIVERY",
                "数字交付部",
                "ACTIVE",
                2,
                false,
                4L
            )),
            java.util.Optional.of(new OrganizationUnitRecord(
                12L,
                "DELIVERY",
                "数字交付部",
                "ACTIVE",
                2,
                true,
                5L
            ))
        );

        var result = service.apply(1L, prepared, 4L);

        assertThat(result.managementDepartment()).isTrue();
        verify(systemRoles).lockSuperAdminManagementWrite(1L, List.of(7L, 8L, 9L, 10L));
        verify(systemRoles).invalidateAuthorizationSessions(
            7L,
            1L,
            "ORGANIZATION_MANAGEMENT_ROLE_CHANGED"
        );
        verify(systemRoles).invalidateAuthorizationSessions(
            8L,
            1L,
            "ORGANIZATION_MANAGEMENT_ROLE_CHANGED"
        );
        verify(systemRoles).invalidateAuthorizationSessions(
            9L,
            1L,
            "ORGANIZATION_MANAGEMENT_ROLE_CHANGED"
        );
        verify(systemRoles).invalidateAuthorizationSessions(
            10L,
            1L,
            "ORGANIZATION_MANAGEMENT_ROLE_CHANGED"
        );
    }

    private static PreparedOrganizationManagementChange preparedChange(long version) {
        return new PreparedOrganizationManagementChange(
            12L,
            version,
            true,
            List.of(7L, 8L, 9L),
            "request-digest",
            new com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary(
                "ORGANIZATION_MANAGEMENT",
                null,
                "数字交付部",
                0,
                1,
                List.of("COMPANY_MANAGEMENT"),
                "ORGANIZATION_UNIT",
                12L,
                3,
                true
            )
        );
    }
}
