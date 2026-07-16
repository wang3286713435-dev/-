package com.zhuoyu.delivery.collaboration.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import java.util.List;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CollaborationPortalServiceTest {

    private CollaborationWebAuthService webAuthService;
    private CollaborationApplicationService collaborationService;
    private JdbcCollaborationPortalRepository repository;
    private CollaborationPortalService service;

    @BeforeEach
    void setUp() {
        webAuthService = mock(CollaborationWebAuthService.class);
        collaborationService = mock(CollaborationApplicationService.class);
        repository = mock(JdbcCollaborationPortalRepository.class);
        service = new CollaborationPortalService(webAuthService, collaborationService, repository);
    }

    @Test
    void lobbyProjectsAreAlwaysResolvedFromTheAuthenticatedLobbyUser() {
        var expected = List.of(new PortalDtos.ProjectSummary(503L, "P-A", "甲项目", List.of("参与人")));
        when(webAuthService.requireLobbyUser("lobby-cookie"))
            .thenReturn(new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COMPANY));
        when(repository.findActiveProjectsForUser(7L)).thenReturn(expected);

        assertThat(service.listProjects("lobby-cookie")).isEqualTo(expected);

        var order = inOrder(webAuthService, repository);
        order.verify(webAuthService).requireLobbyUser("lobby-cookie");
        order.verify(repository).findActiveProjectsForUser(7L);
    }

    @Test
    void memberReadValidatesTheFixedProjectWorkspaceBeforeQueryingThatProject() {
        var expected = List.of(new PortalDtos.ProjectMember(
            81L, 7L, "参与人", "138****8000", "INTERNAL", null, null,
            List.of(901L), List.of("参与人"), "ACTIVE"
        ));
        when(repository.findProjectMembers(503L)).thenReturn(expected);

        assertThat(service.listMembers(503L, "workspace-token")).isEqualTo(expected);

        var order = inOrder(collaborationService, repository);
        order.verify(collaborationService).requireWorkspacePermission(
            503L, "workspace-token", "TEAM", "VIEW",
            com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
        );
        order.verify(repository).findProjectMembers(503L);
    }

    @Test
    void roleReadValidatesTheFixedProjectWorkspaceBeforeQueryingThatProject() {
        var expected = List.of(new PortalDtos.ProjectRole(
            901L, "PARTICIPANT", "参与人", true, List.of()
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
        var expected = new CollaborationDtos.WorkspaceSessionResponse(
            "workspace-token", 503L, "甲项目", "PARTICIPANT", "参与人",
            "/p/503/overview", Instant.parse("2026-07-13T13:00:00Z")
        );
        when(webAuthService.requireLobbyUser("lobby-cookie"))
            .thenReturn(new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COMPANY));
        when(collaborationService.enterProject(7L, 503L)).thenReturn(expected);

        assertThat(service.enterProject("lobby-cookie", 503L)).isEqualTo(expected);

        var order = inOrder(webAuthService, collaborationService);
        order.verify(webAuthService).requireLobbyUser("lobby-cookie");
        order.verify(collaborationService).enterProject(7L, 503L);
    }
}
