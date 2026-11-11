package com.zhuoyu.delivery.collaboration.portal;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationPortalService {

    private final CollaborationWebAuthService webAuthService;
    private final CollaborationApplicationService collaborationService;
    private final JdbcCollaborationPortalRepository repository;
    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway projectAuthorization;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectTeamReconciliationService reconciliation;
    private final MessagingRepository messagingRepository;
    private final CollaborationMessagingFeatureGate messagingFeatureGate;

    public CollaborationPortalService(
        CollaborationWebAuthService webAuthService,
        CollaborationApplicationService collaborationService,
        JdbcCollaborationPortalRepository repository,
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway projectAuthorization,
        ProjectSpaceRepository projectSpaces,
        ProjectTeamReconciliationService reconciliation,
        MessagingRepository messagingRepository,
        CollaborationMessagingFeatureGate messagingFeatureGate
    ) {
        this.webAuthService = webAuthService;
        this.collaborationService = collaborationService;
        this.repository = repository;
        this.projectAccess = projectAccess;
        this.projectAuthorization = projectAuthorization;
        this.projectSpaces = projectSpaces;
        this.reconciliation = reconciliation;
        this.messagingRepository = messagingRepository;
        this.messagingFeatureGate = messagingFeatureGate;
    }

    public List<PortalDtos.ProjectSummary> listProjects(String lobbyCookie) {
        var lobbyUser = webAuthService.requireLobbyUser(lobbyCookie);
        if (lobbyUser.accountType() == UserAccountType.COLLAB_EXTERNAL) {
            if (projectAuthorization.usesSimpleProjectMembership()) { return List.of(); }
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
        if (projectAuthorization.usesSimpleProjectMembership()) {
            var accessible = projectAccess.listAccessibleProjects(userId);
            var temporaryIds = repository.findTemporaryProjectIds(accessible.stream().map(project -> project.id()).toList());
            return accessible.stream()
                .map(project -> new PortalDtos.ProjectSummary(project.id(), project.code(), project.name(),
                    List.of("SUPER_ADMIN".equals(project.roleCode()) ? "管理员" : "员工"),
                    temporaryIds.contains(project.id()) ? "TEMPORARY" : "PROJECT"))
                .toList();
        }
        return repository.findInternalProjectsForUser(userId);
    }

    public List<PortalDtos.CollaborationProjectMemberDirectoryEntry> listMembers(
        Long projectId,
        String workspaceToken
    ) {
        var workspace = collaborationService.requireProjectDirectoryWorkspace(projectId, workspaceToken);
        requireDirectoryView(projectId, workspace, workspaceToken);
        reconciliation.reconcileProject(projectId);
        workspace = collaborationService.requireProjectDirectoryWorkspace(projectId, workspaceToken);
        requireDirectoryView(projectId, workspace, workspaceToken);
        messagingRepository.assignMissingActiveInternalMemberPublicIds(projectId);
        var rows = repository.findProjectDirectoryRows(projectId);
        boolean requesterCanChat = messagingFeatureGate.isEnabled()
            && workspace.memberType() == ProjectMembership.MemberType.INTERNAL
            && projectAuthorization.isAllowed(
                workspace.userId(),
                projectId,
                "CHAT:VIEW:PROJECT",
                "PROJECT"
            )
            && projectAuthorization.isAllowed(
                workspace.userId(),
                projectId,
                "CHAT:SEND:PROJECT",
                "PROJECT"
            );
        Set<Long> targetChatViewUserIds =
            requesterCanChat
                ? allowedChatViewTargets(projectId, rows)
                : Set.of();
        Long requesterUserId = workspace.userId();
        return rows.stream()
            .map(row -> toDirectoryEntry(
                row,
                requesterUserId,
                requesterCanChat,
                targetChatViewUserIds
            ))
            .toList();
    }

    private void requireDirectoryView(
        Long projectId,
        CollaborationApplicationService.ProjectDirectoryWorkspaceAuthorization workspace,
        String workspaceToken
    ) {
        if (workspace.memberType() == ProjectMembership.MemberType.EXTERNAL) {
            collaborationService.requireWorkspacePermission(
                projectId,
                workspaceToken,
                "TEAM",
                "VIEW",
                DataScope.PROJECT
            );
            return;
        }
        if (!projectAuthorization.isAllowed(
            workspace.userId(),
            projectId,
            "TEAM:VIEW:PROJECT",
            "PROJECT"
        )) {
            throw new BusinessException(
                "COLLABORATION_ACTION_DENIED",
                "当前项目角色无权查看项目通讯录",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private Set<Long> allowedChatViewTargets(
        Long projectId,
        List<JdbcCollaborationPortalRepository.ProjectDirectoryRow> rows
    ) {
        var internalUserIds = rows.stream()
            .filter(row -> "ACTIVE".equals(row.userStatus()))
            .map(JdbcCollaborationPortalRepository.ProjectDirectoryRow::member)
            .filter(member -> "INTERNAL".equals(member.memberType())
                && "ACTIVE".equals(member.status()))
            .map(PortalDtos.ProjectMember::userId)
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        return projectAuthorization.listAllowedUserIds(
            projectId,
            internalUserIds,
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );
    }

    private PortalDtos.CollaborationProjectMemberDirectoryEntry toDirectoryEntry(
        JdbcCollaborationPortalRepository.ProjectDirectoryRow row,
        Long requesterUserId,
        boolean requesterCanChat,
        Set<Long> targetChatViewUserIds
    ) {
        PortalDtos.ProjectMember member = row.member();
        boolean currentUser = java.util.Objects.equals(requesterUserId, member.userId());
        PortalDtos.DirectConversationState state;
        if (currentUser) {
            state = PortalDtos.DirectConversationState.SELF;
        } else if ("EXTERNAL".equals(member.memberType())) {
            state = PortalDtos.DirectConversationState.EXTERNAL;
        } else if (!"INTERNAL".equals(member.memberType())
            || !"ACTIVE".equals(member.status())
            || !"ACTIVE".equals(row.userStatus())) {
            state = PortalDtos.DirectConversationState.MEMBER_DISABLED;
        } else if (!requesterCanChat) {
            state = PortalDtos.DirectConversationState.REQUESTER_CHAT_FORBIDDEN;
        } else if (!targetChatViewUserIds.contains(member.userId())
            || row.memberPublicId() == null
            || row.memberPublicId().isBlank()) {
            state = PortalDtos.DirectConversationState.TARGET_CHAT_UNAVAILABLE;
        } else {
            state = PortalDtos.DirectConversationState.AVAILABLE;
        }
        return PortalDtos.CollaborationProjectMemberDirectoryEntry.from(
            member,
            state,
            state == PortalDtos.DirectConversationState.AVAILABLE ? row.memberPublicId() : null,
            currentUser
        );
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
