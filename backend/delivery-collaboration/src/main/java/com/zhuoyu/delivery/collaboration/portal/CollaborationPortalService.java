package com.zhuoyu.delivery.collaboration.portal;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class CollaborationPortalService {

    private final CollaborationWebAuthService webAuthService;
    private final CollaborationApplicationService collaborationService;
    private final JdbcCollaborationPortalRepository repository;

    public CollaborationPortalService(
        CollaborationWebAuthService webAuthService,
        CollaborationApplicationService collaborationService,
        JdbcCollaborationPortalRepository repository
    ) {
        this.webAuthService = webAuthService;
        this.collaborationService = collaborationService;
        this.repository = repository;
    }

    public List<PortalDtos.ProjectSummary> listProjects(String lobbyCookie) {
        Long userId = webAuthService.requireLobbyUser(lobbyCookie).userId();
        return repository.findActiveProjectsForUser(userId);
    }

    public List<PortalDtos.ProjectMember> listMembers(Long projectId, String workspaceToken) {
        collaborationService.requireWorkspacePermission(projectId, workspaceToken, "TEAM", "VIEW", DataScope.PROJECT);
        return repository.findProjectMembers(projectId);
    }

    public List<PortalDtos.ProjectRole> listRoles(Long projectId, String workspaceToken) {
        collaborationService.requireWorkspacePermission(projectId, workspaceToken, "TEAM", "VIEW", DataScope.PROJECT);
        return repository.findProjectRoles(projectId);
    }

    public List<PortalDtos.ProjectUnit> listUnits(Long projectId, String workspaceToken) {
        collaborationService.requireWorkspacePermission(projectId, workspaceToken, "TEAM", "VIEW", DataScope.PROJECT);
        return repository.findProjectUnits(projectId);
    }

    public CollaborationDtos.WorkspaceSessionResponse enterProject(String lobbyCookie, Long projectId) {
        Long userId = webAuthService.requireLobbyUser(lobbyCookie).userId();
        return collaborationService.enterProject(userId, projectId);
    }
}
