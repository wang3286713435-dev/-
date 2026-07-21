package com.zhuoyu.delivery.collaboration.session.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.WorkspaceSession;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class WorkspaceAccessServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-20T08:00:00Z");
    private static final String RAW_TOKEN = "workspace-token";
    private static final Long PROJECT_ID = 503L;
    private static final ProjectPermission BIM_VIEW = new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    private JdbcWorkspaceSessionRepository workspaceSessions;
    private UserAccountRepository userAccounts;
    private ProjectAccessApplicationService projectAccess;
    private ProjectSpaceRepository projectSpaces;
    private ProjectTeamReconciliationService teamReconciliation;
    private ProjectMembershipGuard membershipGuard;
    private ProjectRoleRepository projectRoles;
    private CollaborationTokenCodec tokenCodec;
    private WorkspaceAccessService service;

    @BeforeEach
    void setUp() {
        workspaceSessions = mock(JdbcWorkspaceSessionRepository.class);
        userAccounts = mock(UserAccountRepository.class);
        projectAccess = mock(ProjectAccessApplicationService.class);
        projectSpaces = mock(ProjectSpaceRepository.class);
        teamReconciliation = mock(ProjectTeamReconciliationService.class);
        membershipGuard = mock(ProjectMembershipGuard.class);
        projectRoles = mock(ProjectRoleRepository.class);
        tokenCodec = new CollaborationTokenCodec();
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeCompanyUser()));
        when(projectAccess.requireAccessibleProject(7L, PROJECT_ID)).thenReturn(accessibleProject());
        when(projectSpaces.findByProjectId(PROJECT_ID)).thenReturn(Optional.of(activeProjectSpace()));
        when(teamReconciliation.reconcileMemberCommitted(PROJECT_ID, 7L)).thenReturn(
            new ProjectTeamReconciliationService.MemberReconciliationResult(
                81L,
                ProjectTeamReconciliationService.Outcome.UNCHANGED,
                false
            )
        );
        service = new WorkspaceAccessService(
            workspaceSessions,
            userAccounts,
            projectAccess,
            projectSpaces,
            teamReconciliation,
            membershipGuard,
            projectRoles,
            tokenCodec,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void crossProjectWorkspaceTokenIsRevokedBeforeAnyDownstreamLookup() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(activeSession()));

        assertThatThrownBy(() -> service.requireAccess(999L, RAW_TOKEN, BIM_VIEW))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus().value()).isEqualTo(403))
            .extracting("code")
            .isEqualTo("COLLAB_PROJECT_CONTEXT_MISMATCH");

        var repositoryOrder = inOrder(workspaceSessions);
        repositoryOrder.verify(workspaceSessions).findActive(digest, NOW);
        repositoryOrder.verify(workspaceSessions).revoke(digest, NOW);
        repositoryOrder.verifyNoMoreInteractions();
        verifyNoInteractions(userAccounts, projectAccess, projectSpaces, teamReconciliation);
        verifyNoInteractions(membershipGuard, projectRoles);
    }

    @Test
    void inactiveCompanyAccountRevokesSessionBeforeCoreOrMemberLookup() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(activeSession()));
        when(userAccounts.findById(7L)).thenReturn(Optional.of(new UserAccount(
            7L,
            "disabled",
            "hash",
            "已停用员工",
            "DISABLED",
            UserAccountType.COMPANY,
            null,
            null,
            null
        )));

        assertSessionError("COLLAB_SESSION_STALE");

        verify(workspaceSessions).revoke(digest, NOW);
        verifyNoInteractions(projectAccess, membershipGuard, projectRoles);
    }

    @Test
    void revokedCoreProjectAccessRevokesSessionBeforeCollaborationMemberLookup() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(activeSession()));
        when(projectAccess.requireAccessibleProject(7L, PROJECT_ID)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "当前项目不存在或无权访问",
            HttpStatus.NOT_FOUND
        ));

        assertSessionError("COLLAB_SESSION_STALE");

        verify(workspaceSessions).revoke(digest, NOW);
        verifyNoInteractions(membershipGuard, projectRoles);
    }

    @Test
    void disabledProjectSpaceRevokesSessionBeforeReconciliationOrMemberLookup() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(activeSession()));
        when(projectSpaces.findByProjectId(PROJECT_ID)).thenReturn(Optional.of(new ProjectSpace(
            31L,
            PROJECT_ID,
            ProjectSpace.Status.DISABLED,
            7L,
            NOW.minusSeconds(7200)
        )));

        assertSessionError("COLLAB_SESSION_STALE");

        verify(workspaceSessions).revoke(digest, NOW);
        verifyNoInteractions(teamReconciliation, membershipGuard, projectRoles);
    }

    @Test
    void liveCoreRoleChangeRevokesSessionBeforeMemberAndPermissionLookup() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(activeSession()));
        when(teamReconciliation.reconcileMemberCommitted(PROJECT_ID, 7L)).thenReturn(
            new ProjectTeamReconciliationService.MemberReconciliationResult(
                81L,
                ProjectTeamReconciliationService.Outcome.DISABLED,
                true
            )
        );

        assertSessionError("COLLAB_SESSION_STALE");

        verify(workspaceSessions).revoke(digest, NOW);
        verifyNoInteractions(membershipGuard, projectRoles);
    }

    @Test
    void missingOrRepositoryFilteredExpiredWorkspaceSessionIsRejectedBeforeMemberLookup() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW))
            .thenReturn(Optional.empty());

        assertSessionError("COLLAB_SESSION_EXPIRED");

        verify(workspaceSessions).findActive(digest, NOW);
        verify(workspaceSessions, never()).revoke(digest, NOW);
        verifyNoInteractions(userAccounts, projectAccess, projectSpaces, teamReconciliation);
        verifyNoInteractions(membershipGuard, projectRoles);
    }

    @Test
    void inactiveMemberRevokesWorkspaceSessionAndReturnsStale() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(activeSession()));
        when(membershipGuard.requireActive(PROJECT_ID, 7L)).thenThrow(new BusinessException(
            "COLLAB_ACTIVE_MEMBERSHIP_REQUIRED",
            "当前项目成员不存在或已失效",
            HttpStatus.NOT_FOUND
        ));

        assertSessionError("COLLAB_SESSION_STALE");

        verify(membershipGuard).requireActive(PROJECT_ID, 7L);
        verify(workspaceSessions).revoke(digest, NOW);
        verifyNoInteractions(projectRoles);
    }

    @Test
    void authVersionDriftRevokesWorkspaceSessionBeforePermissionLookup() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(activeSession()));
        when(membershipGuard.requireActive(PROJECT_ID, 7L)).thenReturn(activeMember(5L));

        assertSessionError("COLLAB_SESSION_STALE");

        verify(workspaceSessions).revoke(digest, NOW);
        verifyNoInteractions(projectRoles);
    }

    @Test
    void insufficientActionScopeIsDeniedWithoutRevokingValidSession() {
        TokenDigest digest = digest();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(activeSession()));
        when(membershipGuard.requireActive(PROJECT_ID, 7L)).thenReturn(activeMember(4L));
        when(projectRoles.findEffectivePermissions(PROJECT_ID, 81L)).thenReturn(List.of(
            new ProjectPermission("BIM", "VIEW", DataScope.SHARED)
        ));

        assertThatThrownBy(() -> service.requireAccess(PROJECT_ID, RAW_TOKEN, BIM_VIEW))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus().value()).isEqualTo(403))
            .extracting("code")
            .isEqualTo("COLLAB_ACTION_FORBIDDEN");

        verify(projectRoles).findEffectivePermissions(PROJECT_ID, 81L);
        verify(workspaceSessions, never()).revoke(digest, NOW);
    }

    @Test
    void validWorkspaceMemberAndPermissionReturnReusableAccessContext() {
        TokenDigest digest = digest();
        WorkspaceSession session = activeSession();
        when(workspaceSessions.findActive(digest, NOW)).thenReturn(Optional.of(session));
        when(membershipGuard.requireActive(PROJECT_ID, 7L)).thenReturn(activeMember(4L));
        when(projectRoles.findEffectivePermissions(PROJECT_ID, 81L)).thenReturn(List.of(BIM_VIEW));

        WorkspaceAccessContext context = service.requireAccess(PROJECT_ID, RAW_TOKEN, BIM_VIEW);

        assertThat(context).isEqualTo(new WorkspaceAccessContext(
            101L,
            7L,
            PROJECT_ID,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            NOW.plusSeconds(1800)
        ));
        verify(workspaceSessions, never()).revoke(digest, NOW);
    }

    @Test
    void capabilityBoundWorkspaceIdRevalidatesTheSamePrincipalAndPermission() {
        WorkspaceSession session = activeSession();
        when(workspaceSessions.findActiveById(101L, NOW)).thenReturn(Optional.of(session));
        when(membershipGuard.requireActive(PROJECT_ID, 7L)).thenReturn(activeMember(4L));
        when(projectRoles.findEffectivePermissions(PROJECT_ID, 81L)).thenReturn(List.of(BIM_VIEW));

        WorkspaceAccessContext context = service.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, BIM_VIEW
        );

        assertThat(context).isEqualTo(new WorkspaceAccessContext(
            101L,
            7L,
            PROJECT_ID,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            NOW.plusSeconds(1800)
        ));
        verify(workspaceSessions, never()).revokeById(101L, NOW);
    }

    @Test
    void capabilityPrincipalMismatchRevokesWorkspaceBeforeAnyLiveIdentityLookup() {
        when(workspaceSessions.findActiveById(101L, NOW)).thenReturn(Optional.of(activeSession()));

        assertThatThrownBy(() -> service.requireSessionAccess(
            101L, 8L, PROJECT_ID, 81L, 4L, BIM_VIEW
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");

        verify(workspaceSessions).revokeById(101L, NOW);
        verifyNoInteractions(userAccounts, projectAccess, projectSpaces, teamReconciliation);
        verifyNoInteractions(membershipGuard, projectRoles);
    }

    @Test
    void crossProjectResourceIsHiddenAsNotFound() {
        WorkspaceAccessContext context = new WorkspaceAccessContext(
            101L,
            7L,
            PROJECT_ID,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            NOW.plusSeconds(1800)
        );

        assertThatThrownBy(() -> service.requireResourceProject(context, 999L))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus().value()).isEqualTo(404))
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    private void assertSessionError(String expectedCode) {
        assertThatThrownBy(() -> service.requireAccess(PROJECT_ID, RAW_TOKEN, BIM_VIEW))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo(expectedCode);
    }

    private TokenDigest digest() {
        return new TokenDigest(tokenCodec.sha256(RAW_TOKEN));
    }

    private WorkspaceSession activeSession() {
        return new WorkspaceSession(101L, 7L, PROJECT_ID, 81L, 4L, NOW.plusSeconds(1800));
    }

    private ProjectMembership activeMember(long authVersion) {
        return new ProjectMembership(
            81L,
            PROJECT_ID,
            7L,
            null,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE,
            authVersion,
            7L,
            NOW.minusSeconds(3600)
        );
    }

    private UserAccount activeCompanyUser() {
        return new UserAccount(
            7L,
            "employee",
            "hash",
            "项目员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            null,
            null,
            null
        );
    }

    private AccessibleProject accessibleProject() {
        return new AccessibleProject(
            PROJECT_ID,
            "P-503",
            "测试项目",
            "BIM",
            "ACTIVE",
            "项目负责人",
            "DELIVERY_ENGINEER",
            "交付工程师"
        );
    }

    private ProjectSpace activeProjectSpace() {
        return new ProjectSpace(
            31L,
            PROJECT_ID,
            ProjectSpace.Status.ACTIVE,
            7L,
            NOW.minusSeconds(7200)
        );
    }
}
