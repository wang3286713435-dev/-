package com.zhuoyu.delivery.collaboration.membership.application;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ProjectTeamWriteGuard {

    private final ProjectSpaceRepository projectSpaces;
    private final ProjectMembershipRepository memberships;
    private final ProjectRoleRepository roles;
    private final CoreProjectMembershipSource coreMemberships;
    private final ProjectTeamReconciliationService reconciliation;
    private final TransactionTemplate transactionTemplate;
    private com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway authorization;

    @org.springframework.beans.factory.annotation.Autowired
    public void setAuthorization(com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway authorization) {
        this.authorization = authorization;
    }

    public ProjectTeamWriteGuard(
        ProjectSpaceRepository projectSpaces,
        ProjectMembershipRepository memberships,
        ProjectRoleRepository roles,
        CoreProjectMembershipSource coreMemberships,
        ProjectTeamReconciliationService reconciliation,
        PlatformTransactionManager transactionManager
    ) {
        this.projectSpaces = projectSpaces;
        this.memberships = memberships;
        this.roles = roles;
        this.coreMemberships = coreMemberships;
        this.reconciliation = reconciliation;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public ProjectMembership requireManager(Long actorUserId, Long projectId) {
        if (authorization != null && authorization.usesSimpleProjectMembership()) {
            authorization.requireAllowed(actorUserId, projectId, "TEAM:MANAGE:PROJECT", "PROJECT");
        }
        var result = reconciliation.reconcileMemberCommitted(projectId, actorUserId);
        if (result.authorizationChanged()) {
            throw staleSession();
        }
        ProjectMembership actor = transactionTemplate.execute(status -> requireLockedManager(actorUserId, projectId));
        if (actor == null) {
            throw managerRequired();
        }
        return actor;
    }

    private ProjectMembership requireLockedManager(Long actorUserId, Long projectId) {
        coreMemberships.lockProjectForShare(projectId);
        ProjectSpace space = projectSpaces.findByProjectIdForUpdate(projectId)
            .filter(candidate -> candidate.status() == ProjectSpace.Status.ACTIVE)
            .orElseThrow(ProjectTeamWriteGuard::managerRequired);
        if (!projectId.equals(space.projectId())) {
            throw managerRequired();
        }
        boolean currentProjectAdmin = coreMemberships
            .lockActiveProjectMembersInOrder(projectId, java.util.List.of(actorUserId))
            .stream()
            .anyMatch(role -> actorUserId.equals(role.userId())
                && "PROJECT_ADMIN".equals(role.roleCode()));
        ProjectMembership actor = memberships.findInternalByProjectAndUserForUpdate(projectId, actorUserId)
            .filter(ProjectMembership::isActive)
            .orElseThrow(ProjectTeamWriteGuard::managerRequired);
        boolean currentProjectOwner = roles.memberHasRole(
            projectId,
            actor.id(),
            SystemRoleCode.PROJECT_OWNER.code()
        );
        boolean teamManageAllowed = roles.findEffectivePermissions(projectId, actor.id()).stream()
            .anyMatch(permission -> "TEAM".equals(permission.moduleCode())
                && "MANAGE".equals(permission.actionCode())
                && permission.dataScope().covers(DataScope.PROJECT));
        boolean simpleMode = authorization != null && authorization.usesSimpleProjectMembership();
        if (simpleMode) {
            authorization.requireAllowed(actorUserId, projectId, "TEAM:MANAGE:PROJECT", "PROJECT");
        }
        if (!simpleMode && (!currentProjectAdmin || !currentProjectOwner || !teamManageAllowed)) {
            throw managerRequired();
        }
        return actor;
    }

    public static BusinessException staleSession() {
        return new BusinessException(
            "COLLAB_SESSION_STALE",
            "权限已变化，请重新进入项目",
            HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException managerRequired() {
        return new BusinessException(
            "COLLAB_PROJECT_MANAGER_REQUIRED",
            "只有当前项目负责人可以管理项目团队",
            HttpStatus.FORBIDDEN
        );
    }
}
