package com.zhuoyu.delivery.collaboration.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class CollaborationPortalServiceTest {

    private CollaborationWebAuthService webAuthService;
    private CollaborationApplicationService collaborationService;
    private JdbcCollaborationPortalRepository repository;
    private ProjectAccessApplicationService projectAccess;
    private ProjectSpaceRepository projectSpaces;
    private ProjectTeamReconciliationService reconciliation;
    private CollaborationPortalService service;

    @BeforeEach
    void setUp() {
        webAuthService = mock(CollaborationWebAuthService.class);
        collaborationService = mock(CollaborationApplicationService.class);
        repository = mock(JdbcCollaborationPortalRepository.class);
        projectAccess = mock(ProjectAccessApplicationService.class);
        projectSpaces = mock(ProjectSpaceRepository.class);
        reconciliation = mock(ProjectTeamReconciliationService.class);
        service = new CollaborationPortalService(
            webAuthService,
            collaborationService,
            repository,
            projectAccess,
            projectSpaces,
            reconciliation
        );
    }

    @Test
    void companyLobbyUsesCoreAuthorizedProjectsAndReconcilesOnlyInitializedSpaces() {
        var expected = List.of(
            new PortalDtos.ProjectSummary(503L, "P-A", "甲项目", List.of("参与人")),
            new PortalDtos.ProjectSummary(504L, "P-B", "乙项目", List.of())
        );
        when(webAuthService.requireLobbyUser("lobby-cookie"))
            .thenReturn(new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COMPANY));
        when(projectAccess.listAccessibleProjects(7L)).thenReturn(List.of(
            project(503L, "P-A", "甲项目"),
            project(504L, "P-B", "乙项目")
        ));
        when(projectSpaces.findByProjectId(503L)).thenReturn(java.util.Optional.of(new ProjectSpace(
            31L, 503L, ProjectSpace.Status.ACTIVE, 7L, Instant.EPOCH
        )));
        when(projectSpaces.findByProjectId(504L)).thenReturn(java.util.Optional.empty());
        when(repository.findInternalProjectsForUser(7L)).thenReturn(expected);

        assertThat(service.listProjects("lobby-cookie")).isEqualTo(expected);

        var order = inOrder(webAuthService, projectAccess, reconciliation, repository);
        order.verify(webAuthService).requireLobbyUser("lobby-cookie");
        order.verify(projectAccess).listAccessibleProjects(7L);
        order.verify(reconciliation).reconcileMember(503L, 7L);
        order.verify(repository).findInternalProjectsForUser(7L);
        verify(reconciliation, never()).reconcileMember(504L, 7L);
    }

    @Test
    void companyLobbyReconcilesAFormerlyActiveMembershipAfterCoreAccessIsRevoked() {
        when(webAuthService.requireLobbyUser("lobby-cookie"))
            .thenReturn(new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COMPANY));
        when(projectAccess.listAccessibleProjects(7L)).thenReturn(List.of());
        when(repository.findActiveInternalMembershipProjectIdsForUser(7L))
            .thenReturn(List.of(503L));
        when(projectSpaces.findByProjectId(503L)).thenReturn(java.util.Optional.of(new ProjectSpace(
            31L, 503L, ProjectSpace.Status.ACTIVE, 7L, Instant.EPOCH
        )));
        when(repository.findInternalProjectsForUser(7L)).thenReturn(List.of());

        assertThat(service.listProjects("lobby-cookie")).isEmpty();

        var order = inOrder(projectAccess, repository, reconciliation);
        order.verify(projectAccess).listAccessibleProjects(7L);
        order.verify(repository).findActiveInternalMembershipProjectIdsForUser(7L);
        order.verify(reconciliation).reconcileMember(503L, 7L);
        order.verify(repository).findInternalProjectsForUser(7L);
    }

    @Test
    void companyLobbyReconcilesAnAuthorizedExistingMembershipOnlyOnce() {
        var expected = List.of(new PortalDtos.ProjectSummary(
            503L, "P-A", "甲项目", List.of("参与人")
        ));
        when(webAuthService.requireLobbyUser("lobby-cookie"))
            .thenReturn(new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COMPANY));
        when(projectAccess.listAccessibleProjects(7L))
            .thenReturn(List.of(project(503L, "P-A", "甲项目")));
        when(repository.findActiveInternalMembershipProjectIdsForUser(7L))
            .thenReturn(List.of(503L));
        when(projectSpaces.findByProjectId(503L)).thenReturn(java.util.Optional.of(new ProjectSpace(
            31L, 503L, ProjectSpace.Status.ACTIVE, 7L, Instant.EPOCH
        )));
        when(repository.findInternalProjectsForUser(7L)).thenReturn(expected);

        assertThat(service.listProjects("lobby-cookie")).isEqualTo(expected);

        verify(projectSpaces, times(1)).findByProjectId(503L);
        verify(reconciliation, times(1)).reconcileMember(503L, 7L);
    }

    @Test
    void externalLobbyReadsOnlyActivatedExternalMembershipsWithoutInternalReconciliation() {
        var expected = List.of(new PortalDtos.ProjectSummary(503L, "P-A", "甲项目", List.of("外部参与方")));
        when(webAuthService.requireLobbyUser("lobby-cookie"))
            .thenReturn(new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COLLAB_EXTERNAL));
        when(repository.findExternalProjectsForUser(7L)).thenReturn(expected);

        assertThat(service.listProjects("lobby-cookie")).isEqualTo(expected);

        verify(repository).findExternalProjectsForUser(7L);
        verify(projectAccess, never()).listAccessibleProjects(7L);
        verify(reconciliation, never()).reconcileMember(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void memberReadValidatesTheFixedProjectWorkspaceBeforeQueryingThatProject() {
        var expected = List.of(new PortalDtos.ProjectMember(
            81L, 7L, "参与人", "138****8000", "INTERNAL", null, null,
            List.of(901L), List.of("参与人"), "ACTIVE", 4L
        ));
        when(repository.findProjectMembers(503L)).thenReturn(expected);

        assertThat(service.listMembers(503L, "workspace-token")).isEqualTo(expected);

        var order = inOrder(collaborationService, reconciliation, repository);
        order.verify(collaborationService).requireWorkspacePermission(
            503L, "workspace-token", "TEAM", "VIEW",
            com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
        );
        order.verify(reconciliation).reconcileProject(503L);
        order.verify(collaborationService).requireWorkspacePermission(
            503L, "workspace-token", "TEAM", "VIEW",
            com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
        );
        order.verify(repository).findProjectMembers(503L);
    }

    @Test
    void roleReadValidatesTheFixedProjectWorkspaceBeforeQueryingThatProject() {
        var expected = List.of(new PortalDtos.ProjectRole(
            901L, "PARTICIPANT", "参与人", "项目参与人", "SYSTEM", "ACTIVE", true, List.of()
        ));
        when(repository.findProjectRoles(503L)).thenReturn(expected);

        assertThat(service.listRoles(503L, "workspace-token")).isEqualTo(expected);

        var order = inOrder(collaborationService, repository);
        order.verify(collaborationService).requireWorkspacePermission(
            503L, "workspace-token", "TEAM", "VIEW",
            com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
        );
        order.verify(repository).findProjectRoles(503L);
    }

    @Test
    void unitReadValidatesTheFixedProjectWorkspaceBeforeQueryingThatProject() {
        var expected = List.of(new PortalDtos.ProjectUnit(301L, "建设单位", "OWNER", "ACTIVE"));
        when(repository.findProjectUnits(503L)).thenReturn(expected);

        assertThat(service.listUnits(503L, "workspace-token")).isEqualTo(expected);

        var order = inOrder(collaborationService, repository);
        order.verify(collaborationService).requireWorkspacePermission(
            503L, "workspace-token", "TEAM", "VIEW",
            com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
        );
        order.verify(repository).findProjectUnits(503L);
    }

    @Test
    void enteringAProjectAuthenticatesTheLobbyBeforeIssuingTheWorkspace() {
        var expected = new CollaborationDtos.BoundWorkspaceResponse(
            503L, "甲项目", "PARTICIPANT", "参与人",
            "/p/503/overview", Instant.parse("2026-07-13T13:00:00Z")
        );
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            "sid-terminal-a",
            1L,
            Instant.parse("2026-07-13T20:00:00Z")
        );
        when(webAuthService.requireLobbyUserAndCsrf("lobby-cookie", "csrf-project-a"))
            .thenReturn(lobbyUser);
        when(collaborationService.enterBoundProject(lobbyUser, 503L)).thenReturn(expected);

        assertThat(service.enterProject("lobby-cookie", "csrf-project-a", 503L)).isEqualTo(expected);

        var order = inOrder(webAuthService, collaborationService);
        order.verify(webAuthService).requireLobbyUserAndCsrf("lobby-cookie", "csrf-project-a");
        order.verify(collaborationService).enterBoundProject(lobbyUser, 503L);
        verify(collaborationService, never()).enterProject(7L, 503L);
    }

    @Test
    void archivedProjectEntryPassesThroughTheMessagesOnlyWorkspaceTarget() {
        var expected = new CollaborationDtos.BoundWorkspaceResponse(
            503L, "甲项目", "PARTICIPANT", "参与人",
            "/p/503/messages", Instant.parse("2026-07-13T13:00:00Z")
        );
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            "sid-terminal-a",
            1L,
            Instant.parse("2026-07-13T20:00:00Z")
        );
        when(webAuthService.requireLobbyUserAndCsrf("lobby-cookie", "csrf-project-a"))
            .thenReturn(lobbyUser);
        when(collaborationService.enterBoundProject(lobbyUser, 503L)).thenReturn(expected);

        assertThat(service.enterProject("lobby-cookie", "csrf-project-a", 503L))
            .isEqualTo(expected);
        verify(collaborationService).enterBoundProject(lobbyUser, 503L);
    }

    @Test
    void invalidCsrfCannotCreateOrSwitchAProjectWorkspace() {
        when(webAuthService.requireLobbyUserAndCsrf("lobby-cookie", "wrong-csrf"))
            .thenThrow(new BusinessException(
                "COLLABORATION_CSRF_INVALID",
                "CSRF 校验失败",
                HttpStatus.FORBIDDEN
            ));

        assertThatThrownBy(() -> service.enterProject(
            "lobby-cookie",
            "wrong-csrf",
            503L
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_CSRF_INVALID");

        verify(collaborationService, never()).enterBoundProject(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    private AccessibleProject project(Long id, String code, String name) {
        return new AccessibleProject(
            id, code, name, "BUILDING", "ACTIVE", "负责人", "DELIVERY_ENGINEER", "交付工程师"
        );
    }
}
