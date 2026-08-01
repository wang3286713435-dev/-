package com.zhuoyu.delivery.core.systemrole.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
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
    @Mock
    private AuthorizationMutationLockService authorizationLocks;

    private SystemRoleApplicationService service;

    @BeforeEach
    void setUp() {
        service = new SystemRoleApplicationService(
            repository,
            sessionRevocations,
            authorizationLocks
        );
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

        var ordered = org.mockito.Mockito.inOrder(
            authorizationLocks,
            repository,
            sessionRevocations
        );
        ordered.verify(authorizationLocks).lockSuperAdminMutex();
        ordered.verify(authorizationLocks).lockAllActiveProjectsForSuperAdminMutation();
        ordered.verify(authorizationLocks).lockUsersForSuperAdminMutation(List.of(1L, 9L));
        ordered.verify(repository).grantSuperAdmin(9L, 1L);
        ordered.verify(sessionRevocations).revokeAllTerminals(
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

        var ordered = org.mockito.Mockito.inOrder(
            authorizationLocks,
            repository,
            sessionRevocations
        );
        ordered.verify(authorizationLocks).lockSuperAdminMutex();
        ordered.verify(authorizationLocks).lockAllActiveProjectsForSuperAdminMutation();
        ordered.verify(authorizationLocks).lockUsersForSuperAdminMutation(List.of(1L, 9L));
        ordered.verify(repository).revokeSuperAdminAndSystemProjectGrants(9L, 1L);
        ordered.verify(sessionRevocations).revokeAllTerminals(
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

    @Test
    void companyManagementCanOpenTheEmployeeAuthorizationCenter() {
        when(repository.hasActiveRole(7L, "SUPER_ADMIN")).thenReturn(false);
        when(repository.hasEffectiveRole(7L, "COMPANY_MANAGEMENT")).thenReturn(true);

        service.requireManagement(7L);

        verify(repository).hasActiveRole(7L, "SUPER_ADMIN");
        verify(repository).hasEffectiveRole(7L, "COMPANY_MANAGEMENT");
    }

    @Test
    void companyManagementCannotPrepareChangesForASuperAdminTarget() {
        when(repository.hasActiveRole(7L, "SUPER_ADMIN")).thenReturn(false);
        when(repository.hasEffectiveRole(7L, "COMPANY_MANAGEMENT")).thenReturn(true);
        when(repository.hasActiveRole(9L, "SUPER_ADMIN")).thenReturn(true);

        assertThatThrownBy(() -> service.requireCanManageEmployee(7L, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_MANAGEMENT_ROLE_CHANGE_FORBIDDEN");
    }

    @Test
    void companyManagementCannotModifyAnotherManagementIdentity() {
        when(repository.hasActiveRole(7L, "SUPER_ADMIN")).thenReturn(false);
        when(repository.hasEffectiveRole(7L, "COMPANY_MANAGEMENT")).thenReturn(true);
        when(repository.hasActiveRole(9L, "SUPER_ADMIN")).thenReturn(false);
        when(repository.hasEffectiveRole(9L, "COMPANY_MANAGEMENT")).thenReturn(true);

        assertThatThrownBy(() -> service.requireCanManageEmployee(7L, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_MANAGEMENT_ROLE_CHANGE_FORBIDDEN");
    }

    @Test
    void ordinaryAccountDeletionStillLocksProjectsUserAndAssignments() {
        service.lockAccountDeletion(9L);

        var ordered = org.mockito.Mockito.inOrder(authorizationLocks);
        ordered.verify(authorizationLocks).lockSuperAdminMutex();
        ordered.verify(authorizationLocks).lockAccountDeletion(9L);
        verify(sessionRevocations, never()).lockAuthorizationChange(9L);
    }

    @Test
    void operatorIsRecheckedAfterMutexProjectsAndSortedUserLocks() {
        when(repository.hasActiveRole(1L, "SUPER_ADMIN")).thenReturn(false);
        when(authorizationLocks.lockAllActiveProjectsForSuperAdminMutation())
            .thenReturn(List.of(7L));

        assertThatThrownBy(() -> service.updateSuperAdmin(1L, 9L, true, true))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN");

        var ordered = org.mockito.Mockito.inOrder(authorizationLocks, repository);
        ordered.verify(authorizationLocks).lockSuperAdminMutex();
        ordered.verify(authorizationLocks).lockAllActiveProjectsForSuperAdminMutation();
        ordered.verify(authorizationLocks).lockUsersForSuperAdminMutation(List.of(1L, 9L));
        ordered.verify(repository).hasActiveRole(1L, "SUPER_ADMIN");
        verify(repository, never()).grantSuperAdmin(9L, 1L);
    }

    @Test
    void disablingAlwaysTakesSuperAdminMutexBeforeTheCurrentUserLock() {
        when(repository.hasAssignedRole(9L, "SUPER_ADMIN")).thenReturn(false);

        service.lockAccountStateChange(9L, false);

        var ordered = org.mockito.Mockito.inOrder(authorizationLocks);
        ordered.verify(authorizationLocks).lockSuperAdminMutex();
        ordered.verify(authorizationLocks).lockUsersForSuperAdminMutation(List.of(9L));
        verify(sessionRevocations, never()).lockAuthorizationChange(9L);
    }

    @Test
    void managementWriteLocksMutexProjectsAndSortedCompanyUsersBeforeRecheckingOperator() {
        when(repository.hasActiveRole(7L, "SUPER_ADMIN")).thenReturn(true);

        service.lockSuperAdminManagementWrite(7L, List.of(9L, 3L));

        var ordered = org.mockito.Mockito.inOrder(authorizationLocks, repository);
        ordered.verify(authorizationLocks).lockSuperAdminMutex();
        ordered.verify(authorizationLocks)
            .lockAllExistingProjectsForSuperAdminMutation();
        ordered.verify(authorizationLocks)
            .lockCompanyUsersForManagementMutation(List.of(3L, 7L, 9L));
        ordered.verify(repository).hasActiveRole(7L, "SUPER_ADMIN");
    }

    @Test
    void companyManagementWriteLocksTheSameBoundaryAndRejectsNoOrdinaryTarget() {
        when(repository.hasActiveRole(7L, "SUPER_ADMIN")).thenReturn(false);
        when(repository.hasEffectiveRole(7L, "COMPANY_MANAGEMENT")).thenReturn(true);
        when(repository.hasActiveRole(3L, "SUPER_ADMIN")).thenReturn(false);
        when(repository.hasActiveRole(9L, "SUPER_ADMIN")).thenReturn(false);

        service.lockManagementWrite(7L, List.of(9L, 3L));

        var ordered = org.mockito.Mockito.inOrder(authorizationLocks, repository);
        ordered.verify(authorizationLocks).lockSuperAdminMutex();
        ordered.verify(authorizationLocks).lockAllExistingProjectsForSuperAdminMutation();
        ordered.verify(authorizationLocks)
            .lockCompanyUsersForManagementMutation(List.of(3L, 7L, 9L));
        ordered.verify(repository).hasActiveRole(7L, "SUPER_ADMIN");
        ordered.verify(repository).hasEffectiveRole(7L, "COMPANY_MANAGEMENT");
        ordered.verify(repository).hasActiveRole(3L, "SUPER_ADMIN");
        ordered.verify(repository).hasActiveRole(9L, "SUPER_ADMIN");
    }

    @Test
    void replacingDirectRolesKeepsTheLastSuperAdminProtection() {
        when(repository.isActiveCompanyUser(9L)).thenReturn(true);
        when(repository.findDirectActiveRoleCodes(9L)).thenReturn(List.of("SUPER_ADMIN"));
        when(repository.countActiveRole("SUPER_ADMIN")).thenReturn(1);

        assertThatThrownBy(() -> service.replaceDirectSystemRolesAfterLock(
            1L,
            9L,
            List.of("COMPANY_MANAGEMENT")
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN");

        verify(repository, never()).revokeSuperAdminAndSystemProjectGrants(9L, 1L);
    }

    @Test
    void replacingDirectRolesCanGrantCompanyManagementWithoutProjectGrantRows() {
        when(repository.isActiveCompanyUser(9L)).thenReturn(true);
        when(repository.findDirectActiveRoleCodes(9L)).thenReturn(List.of());
        when(repository.grantDirectCompanyManagement(9L, 1L)).thenReturn(true);

        boolean changed = service.replaceDirectSystemRolesAfterLock(
            1L,
            9L,
            List.of("COMPANY_MANAGEMENT")
        );

        assertThat(changed).isTrue();
        verify(repository).grantDirectCompanyManagement(9L, 1L);
        verify(repository, never()).grantSuperAdmin(9L, 1L);
    }
}
