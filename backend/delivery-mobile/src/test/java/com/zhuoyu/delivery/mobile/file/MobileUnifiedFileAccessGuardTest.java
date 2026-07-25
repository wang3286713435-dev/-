package com.zhuoyu.delivery.mobile.file;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MobileUnifiedFileAccessGuardTest {

    @Test
    void rejectsAUrlProjectThatDoesNotMatchTheCurrentMobileSessionProject() {
        var guard = new MobileUnifiedFileAccessGuard(
            mock(UserAccountRepository.class),
            mock(ProjectAccessApplicationService.class),
            mock(ProjectSpaceRepository.class),
            mock(ProjectTeamReconciliationService.class),
            mock(ProjectMembershipGuard.class),
            mock(ProjectRoleRepository.class)
        );
        var current = new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L),
            new MobileSessionIdentity(9L, "wx-device-1")
        );

        assertThatThrownBy(() -> guard.require(current, 504L, FileAction.VIEW))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                org.assertj.core.api.Assertions.assertThat(exception.getCode())
                    .isEqualTo("MOBILE_PROJECT_ACCESS_REVOKED"));
    }

    @Test
    void rechecksTheAccountProjectMembershipAndFilePermissionForEveryRequest() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        ProjectTeamReconciliationService teamReconciliation =
            mock(ProjectTeamReconciliationService.class);
        ProjectMembershipGuard membershipGuard = mock(ProjectMembershipGuard.class);
        ProjectRoleRepository projectRoles = mock(ProjectRoleRepository.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            projectSpaces,
            teamReconciliation,
            membershipGuard,
            projectRoles
        );
        var current = current(503L);
        var member = ProjectMembership.activeInternal(88L, 503L, 42L, 1L);
        when(userAccounts.findById(42L)).thenReturn(Optional.of(new UserAccount(
            42L,
            "employee",
            "hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            null,
            null,
            null
        )));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(new ProjectSpace(
            7L,
            503L,
            ProjectSpace.Status.ACTIVE,
            1L,
            Instant.parse("2026-07-24T00:00:00Z")
        )));
        when(membershipGuard.requireActive(503L, 42L)).thenReturn(member);
        when(projectRoles.findEffectivePermissions(503L, 88L)).thenReturn(List.of(
            new ProjectPermission("FILE", "VIEW", DataScope.PROJECT)
        ));

        var context = guard.require(current, 503L, FileAction.VIEW);

        org.assertj.core.api.Assertions.assertThat(context)
            .isEqualTo(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 88L, 1L));
        verify(projectAccess).requireAccessibleProject(42L, 503L);
        verify(teamReconciliation).reconcileMemberCommitted(503L, 42L);
    }

    @Test
    void requiresTheExactFileActionInsteadOfTreatingViewAsPreviewPermission() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        ProjectTeamReconciliationService teamReconciliation =
            mock(ProjectTeamReconciliationService.class);
        ProjectMembershipGuard membershipGuard = mock(ProjectMembershipGuard.class);
        ProjectRoleRepository projectRoles = mock(ProjectRoleRepository.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            projectSpaces,
            teamReconciliation,
            membershipGuard,
            projectRoles
        );
        var member = ProjectMembership.activeInternal(88L, 503L, 42L, 1L);
        when(userAccounts.findById(42L)).thenReturn(Optional.of(new UserAccount(
            42L,
            "employee",
            "hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            null,
            null,
            null
        )));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(new ProjectSpace(
            7L,
            503L,
            ProjectSpace.Status.ACTIVE,
            1L,
            Instant.parse("2026-07-24T00:00:00Z")
        )));
        when(membershipGuard.requireActive(503L, 42L)).thenReturn(member);
        when(projectRoles.findEffectivePermissions(503L, 88L)).thenReturn(List.of(
            new ProjectPermission("FILE", "VIEW", DataScope.PROJECT)
        ));

        assertThatThrownBy(() -> guard.require(current(503L), 503L, FileAction.PREVIEW))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                org.assertj.core.api.Assertions.assertThat(exception.getCode())
                    .isEqualTo("FILE_ACTION_FORBIDDEN"));
    }

    @Test
    void distinguishesProjectRevocationProjectInactiveAndUploadPermissionRevocation() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        ProjectTeamReconciliationService teamReconciliation =
            mock(ProjectTeamReconciliationService.class);
        ProjectMembershipGuard membershipGuard = mock(ProjectMembershipGuard.class);
        ProjectRoleRepository projectRoles = mock(ProjectRoleRepository.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            projectSpaces,
            teamReconciliation,
            membershipGuard,
            projectRoles
        );

        assertThatThrownBy(() -> guard.require(current(503L), 504L, FileAction.VIEW))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_PROJECT_ACCESS_REVOKED");

        when(userAccounts.findById(42L)).thenReturn(Optional.of(new UserAccount(
            42L,
            "employee",
            "hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            null,
            null,
            null
        )));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guard.require(current(503L), 503L, FileAction.VIEW))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_PROJECT_INACTIVE");

        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(new ProjectSpace(
            7L,
            503L,
            ProjectSpace.Status.ACTIVE,
            1L,
            Instant.parse("2026-07-24T00:00:00Z")
        )));
        var member = ProjectMembership.activeInternal(88L, 503L, 42L, 1L);
        when(membershipGuard.requireActive(503L, 42L)).thenReturn(member);
        when(projectRoles.findEffectivePermissions(503L, 88L)).thenReturn(List.of(
            new ProjectPermission("FILE", "VIEW", DataScope.PROJECT)
        ));

        assertThatThrownBy(() -> guard.require(current(503L), 503L, FileAction.UPLOAD))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_UPLOAD_PERMISSION_REVOKED");
    }

    private CurrentMobileSession current(Long projectId) {
        return new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", projectId),
            new MobileSessionIdentity(9L, "wx-device-1")
        );
    }
}
