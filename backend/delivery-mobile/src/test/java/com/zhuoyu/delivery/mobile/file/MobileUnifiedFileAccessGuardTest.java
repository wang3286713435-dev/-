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
import com.zhuoyu.delivery.core.rbac.application.PermissionApplicationService;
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
    void allowsUnifiedFileReadForAnAccessibleDataHubProjectWithoutACollaborationSpace() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            permissions,
            mock(ProjectSpaceRepository.class),
            mock(ProjectTeamReconciliationService.class),
            mock(ProjectMembershipGuard.class),
            mock(ProjectRoleRepository.class)
        );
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
        when(permissions.listPermissionCodes(42L, 505L)).thenReturn(List.of(
            "DATA_STEWARD_FILE_READ"
        ));

        org.assertj.core.api.Assertions.assertThat(
            guard.require(current(505L), 505L, FileAction.VIEW)
        ).extracting(
            MobileUnifiedFileAccessGuard.AccessContext::userId,
            MobileUnifiedFileAccessGuard.AccessContext::projectId
        ).containsExactly(42L, 505L);

        verify(projectAccess).requireAccessibleProject(42L, 505L);
    }

    @Test
    void allowsExactDataHubPreviewWithoutRequiringAnActiveCollaborationSpace() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            permissions,
            mock(ProjectSpaceRepository.class),
            mock(ProjectTeamReconciliationService.class),
            mock(ProjectMembershipGuard.class),
            mock(ProjectRoleRepository.class)
        );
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
        when(permissions.listPermissionCodes(42L, 505L)).thenReturn(List.of(
            "DATA_STEWARD_FILE_PREVIEW"
        ));

        org.assertj.core.api.Assertions.assertThat(
            guard.require(current(505L), 505L, FileAction.PREVIEW)
        ).isEqualTo(new MobileUnifiedFileAccessGuard.AccessContext(42L, 505L, null, 0L));

        verify(projectAccess).requireAccessibleProject(42L, 505L);
        verify(permissions).listPermissionCodes(42L, 505L);
    }

    @Test
    void allowsExactDataHubDownloadWithoutRequiringAnActiveCollaborationSpace() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            mock(ProjectAccessApplicationService.class),
            permissions,
            mock(ProjectSpaceRepository.class),
            mock(ProjectTeamReconciliationService.class),
            mock(ProjectMembershipGuard.class),
            mock(ProjectRoleRepository.class)
        );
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
        when(permissions.listPermissionCodes(42L, 505L)).thenReturn(List.of(
            "DATA_STEWARD_FILE_DOWNLOAD"
        ));

        org.assertj.core.api.Assertions.assertThat(
            guard.require(current(505L), 505L, FileAction.DOWNLOAD)
        ).isEqualTo(new MobileUnifiedFileAccessGuard.AccessContext(42L, 505L, null, 0L));
    }

    @Test
    void rejectsLegacyCollaborationSharePermissionWithoutDataHubDownloadPermission() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            permissions,
            projectSpaces,
            mock(ProjectTeamReconciliationService.class),
            mock(ProjectMembershipGuard.class),
            mock(ProjectRoleRepository.class)
        );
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
        when(permissions.listPermissionCodes(42L, 505L)).thenReturn(List.of(
            "FILE:SHARE:PROJECT"
        ));

        assertThatThrownBy(() -> guard.require(current(505L), 505L, FileAction.SHARE))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_ACTION_FORBIDDEN");

        verify(projectAccess).requireAccessibleProject(42L, 505L);
        verify(permissions).listPermissionCodes(42L, 505L);
        org.mockito.Mockito.verifyNoInteractions(projectSpaces);
    }

    @Test
    void allowsShareWhenTheCompanyEmployeeStillHasDataHubDownloadPermission() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            mock(ProjectAccessApplicationService.class),
            permissions,
            mock(ProjectSpaceRepository.class),
            mock(ProjectTeamReconciliationService.class),
            mock(ProjectMembershipGuard.class),
            mock(ProjectRoleRepository.class)
        );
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
        when(permissions.listPermissionCodes(42L, 505L)).thenReturn(List.of(
            "DATA_STEWARD_FILE_DOWNLOAD"
        ));

        org.assertj.core.api.Assertions.assertThat(
            guard.require(current(505L), 505L, FileAction.SHARE)
        ).isEqualTo(new MobileUnifiedFileAccessGuard.AccessContext(42L, 505L, null, 0L));
    }

    @Test
    void rejectsAUrlProjectThatDoesNotMatchTheCurrentMobileSessionProject() {
        var guard = new MobileUnifiedFileAccessGuard(
            mock(UserAccountRepository.class),
            mock(ProjectAccessApplicationService.class),
            mock(PermissionApplicationService.class),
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
    void rechecksTheAccountProjectAccessAndDataHubFileReadPermissionForEveryRequest() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        ProjectTeamReconciliationService teamReconciliation =
            mock(ProjectTeamReconciliationService.class);
        ProjectMembershipGuard membershipGuard = mock(ProjectMembershipGuard.class);
        ProjectRoleRepository projectRoles = mock(ProjectRoleRepository.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            permissions,
            projectSpaces,
            teamReconciliation,
            membershipGuard,
            projectRoles
        );
        var current = current(503L);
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
        when(permissions.listPermissionCodes(42L, 503L)).thenReturn(List.of(
            "DATA_STEWARD_FILE_READ"
        ));

        var context = guard.require(current, 503L, FileAction.VIEW);

        org.assertj.core.api.Assertions.assertThat(context)
            .isEqualTo(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, null, 0L));
        verify(projectAccess).requireAccessibleProject(42L, 503L);
        verify(permissions).listPermissionCodes(42L, 503L);
    }

    @Test
    void rejectsUnifiedFileReadWhenTheDataHubFilePermissionHasBeenRevoked() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            mock(ProjectAccessApplicationService.class),
            permissions,
            mock(ProjectSpaceRepository.class),
            mock(ProjectTeamReconciliationService.class),
            mock(ProjectMembershipGuard.class),
            mock(ProjectRoleRepository.class)
        );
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
        when(permissions.listPermissionCodes(42L, 505L)).thenReturn(List.of());

        assertThatThrownBy(() -> guard.require(current(505L), 505L, FileAction.VIEW))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_ACTION_FORBIDDEN");
    }

    @Test
    void requiresTheExactFileActionInsteadOfTreatingViewAsPreviewPermission() {
        UserAccountRepository userAccounts = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        ProjectTeamReconciliationService teamReconciliation =
            mock(ProjectTeamReconciliationService.class);
        ProjectMembershipGuard membershipGuard = mock(ProjectMembershipGuard.class);
        ProjectRoleRepository projectRoles = mock(ProjectRoleRepository.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            permissions,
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
        PermissionApplicationService permissions = mock(PermissionApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        ProjectTeamReconciliationService teamReconciliation =
            mock(ProjectTeamReconciliationService.class);
        ProjectMembershipGuard membershipGuard = mock(ProjectMembershipGuard.class);
        ProjectRoleRepository projectRoles = mock(ProjectRoleRepository.class);
        var guard = new MobileUnifiedFileAccessGuard(
            userAccounts,
            projectAccess,
            permissions,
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

        assertThatThrownBy(() -> guard.require(current(503L), 503L, FileAction.UPLOAD))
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
