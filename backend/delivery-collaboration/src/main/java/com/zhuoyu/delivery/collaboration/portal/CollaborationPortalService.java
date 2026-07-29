package com.zhuoyu.delivery.collaboration.portal;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class CollaborationPortalService {

    private final CollaborationWebAuthService webAuthService;
    private final CollaborationApplicationService collaborationService;
    private final JdbcCollaborationPortalRepository repository;
    private final ProjectAccessApplicationService projectAccess;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectTeamReconciliationService reconciliation;

    public CollaborationPortalService(
        CollaborationWebAuthService webAuthService,
        CollaborationApplicationService collaborationService,
        JdbcCollaborationPortalRepository repository,
        ProjectAccessApplicationService projectAccess,
        ProjectSpaceRepository projectSpaces,
        ProjectTeamReconciliationService reconciliation
    ) {
        this.webAuthService = webAuthService;
        this.collaborationService = collaborationService;
        this.repository = repository;
        this.projectAccess = projectAccess;
        this.projectSpaces = projectSpaces;
        this.reconciliation = reconciliation;
    }

    public List<PortalDtos.ProjectSummary> listProjects(String lobbyCookie) {
        var lobbyUser = webAuthService.requireLobbyUser(lobbyCookie);
        if (lobbyUser.accountType() == UserAccountType.COLLAB_EXTERNAL) {
            return repository.findExternalProjectsForUser(lobbyUser.userId());
        }
        Long userId = lobbyUser.userId();
        var reconciliationProjectIds = new LinkedHashSet<Long>();
        projectAccess.listAccessibleProjects(userId).forEach(project -> reconciliationProjectIds.add(project.id()));
        repository.findActiveInternalMembershipProjectIdsForUser(userId)
            .forEach(reconciliationProjectIds::add);
        reconciliationProjectIds.forEach(projectId -> projectSpaces.findByProjectId(projectId)
            .filter(space -> space.status() == ProjectSpace.Status.ACTIVE)
            .ifPresent(ignored -> reconciliation.reconcileMember(projectId, userId)));
        return repository.findInternalProjectsForUser(userId);
    }

    public List<PortalDtos.ProjectMember> listMembers(Long projectId, String workspaceToken) {
        collaborationService.requireWorkspacePermission(projectId, workspaceToken, "TEAM", "VIEW", DataScope.PROJECT);
        reconciliation.reconcileProject(projectId);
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

    public CollaborationDtos.BoundWorkspaceResponse enterProject(
        String lobbyCookie,
        String rawCsrfToken,
        Long projectId
    ) {
        var lobbyUser = webAuthService.requireLobbyUserAndCsrf(lobbyCookie, rawCsrfToken);
        return collaborationService.enterBoundProject(lobbyUser, projectId);
    }
}
