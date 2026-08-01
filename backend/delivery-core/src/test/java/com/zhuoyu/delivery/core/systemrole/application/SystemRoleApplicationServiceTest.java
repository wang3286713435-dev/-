package com.zhuoyu.delivery.core.systemrole.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SystemRoleApplicationServiceTest {

    @Mock
    private SystemRoleRepository repository;
    @Mock
    private UnifiedSessionRevocationService sessionRevocations;

    private SystemRoleApplicationService service;

    @BeforeEach
    void setUp() {
        service = new SystemRoleApplicationService(repository, sessionRevocations);
    }

    @Test
    void managementRequiresPersistedSuperAdminRole() {
        when(repository.hasActiveRole(7L, "SUPER_ADMIN")).thenReturn(false);

        assertThatThrownBy(() -> service.requireSuperAdmin(7L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN");
    }

    @Test
    void grantingSuperAdminCreatesSystemProjectGrantsAndRevokesAllSessions() {
        when(repository.hasActiveRole(1L, "SUPER_ADMIN")).thenReturn(true);
        when(repository.isActiveCompanyUser(9L)).thenReturn(true);
        when(repository.grantSuperAdmin(9L, 1L)).thenReturn(true);

        service.updateSuperAdmin(1L, 9L, true, true);

        verify(repository).grantSuperAdmin(9L, 1L);
        verify(sessionRevocations).revokeAllTerminals(
            9L,
            1L,
            "SYSTEM_ROLE_CHANGED"
        );
    }

    @Test
    void revokingSuperAdminPreservesManualProjectGrants() {
        when(repository.hasActiveRole(1L, "SUPER_ADMIN")).thenReturn(true);
        when(repository.isActiveCompanyUser(9L)).thenReturn(true);
        when(repository.hasActiveRole(9L, "SUPER_ADMIN")).thenReturn(true);
        when(repository.countActiveRole("SUPER_ADMIN")).thenReturn(2);
        when(repository.revokeSuperAdminAndSystemProjectGrants(9L, 1L)).thenReturn(true);

        service.updateSuperAdmin(1L, 9L, false, true);

        verify(repository).revokeSuperAdminAndSystemProjectGrants(9L, 1L);
        verify(sessionRevocations).revokeAllTerminals(
            9L,
            1L,
            "SYSTEM_ROLE_CHANGED"
        );
    }

    @Test
    void lastSuperAdminCannotBeRevoked() {
        when(repository.hasActiveRole(1L, "SUPER_ADMIN")).thenReturn(true);
        when(repository.isActiveCompanyUser(9L)).thenReturn(true);
        when(repository.hasActiveRole(9L, "SUPER_ADMIN")).thenReturn(true);
        when(repository.countActiveRole("SUPER_ADMIN")).thenReturn(1);

        assertThatThrownBy(() -> service.updateSuperAdmin(1L, 9L, false, true))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN");

        verify(repository, never()).revokeSuperAdminAndSystemProjectGrants(9L, 1L);
    }

    @Test
    void roleChangeRequiresExplicitConfirmation() {
        when(repository.hasActiveRole(1L, "SUPER_ADMIN")).thenReturn(true);

        assertThatThrownBy(() -> service.updateSuperAdmin(1L, 9L, true, false))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_SYSTEM_ROLE_CONFIRMATION_REQUIRED");
    }

    @Test
    void roleCodesComeOnlyFromPersistedAssignments() {
        when(repository.findActiveRoleCodes(9L)).thenReturn(List.of("SUPER_ADMIN"));

        service.listSystemRoleCodes(9L);

        verify(repository).findActiveRoleCodes(9L);
    }

    @Test
    void companyManagementUsesDirectOrDepartmentEffectiveAssignment() {
        when(repository.hasEffectiveRole(9L, "COMPANY_MANAGEMENT")).thenReturn(true);

        assertThat(service.isCompanyManagement(9L)).isTrue();

        verify(repository).hasEffectiveRole(9L, "COMPANY_MANAGEMENT");
    }
}
