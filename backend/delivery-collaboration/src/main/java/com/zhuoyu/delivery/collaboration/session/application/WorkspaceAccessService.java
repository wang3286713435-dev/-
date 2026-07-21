package com.zhuoyu.delivery.collaboration.session.application;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.WorkspaceSession;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class WorkspaceAccessService {

    private final JdbcWorkspaceSessionRepository workspaceSessions;
    private final UserAccountRepository userAccounts;
    private final ProjectAccessApplicationService projectAccess;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectTeamReconciliationService teamReconciliation;
    private final ProjectMembershipGuard membershipGuard;
    private final ProjectRoleRepository projectRoles;
    private final CollaborationTokenCodec tokenCodec;
    private final Clock clock;

    public WorkspaceAccessService(
        JdbcWorkspaceSessionRepository workspaceSessions,
        UserAccountRepository userAccounts,
        ProjectAccessApplicationService projectAccess,
        ProjectSpaceRepository projectSpaces,
        ProjectTeamReconciliationService teamReconciliation,
        ProjectMembershipGuard membershipGuard,
        ProjectRoleRepository projectRoles,
        CollaborationTokenCodec tokenCodec,
        Clock clock
    ) {
        this.workspaceSessions = workspaceSessions;
        this.userAccounts = userAccounts;
        this.projectAccess = projectAccess;
        this.projectSpaces = projectSpaces;
        this.teamReconciliation = teamReconciliation;
        this.membershipGuard = membershipGuard;
        this.projectRoles = projectRoles;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
    }

    public WorkspaceAccessContext requireAccess(
        Long requestedProjectId,
        String rawToken,
        ProjectPermission requiredPermission
    ) {
        if (rawToken == null || rawToken.isBlank()) {
            throw sessionExpired();
        }
        Instant now = clock.instant();
        TokenDigest tokenDigest = new TokenDigest(tokenCodec.sha256(rawToken));
        WorkspaceSession session = workspaceSessions.findActive(tokenDigest, now)
            .orElseThrow(WorkspaceAccessService::sessionExpired);
        if (!Objects.equals(session.projectId(), requestedProjectId)) {
            workspaceSessions.revoke(tokenDigest, now);
            throw new BusinessException(
                "COLLAB_PROJECT_CONTEXT_MISMATCH",
                "工作区会话与当前项目不一致，请从正确的项目入口重新进入",
                HttpStatus.FORBIDDEN
            );
        }
        return validateSession(
            session,
            requiredPermission,
            () -> workspaceSessions.revoke(tokenDigest, now)
        );
    }

    public WorkspaceAccessContext requireSessionAccess(
        Long workspaceSessionId,
        Long expectedUserId,
        Long expectedProjectId,
        Long expectedMemberId,
        Long expectedMemberAuthVersion,
        ProjectPermission requiredPermission
    ) {
        Instant now = clock.instant();
        WorkspaceSession session = workspaceSessions.findActiveById(workspaceSessionId, now)
            .orElseThrow(WorkspaceAccessService::sessionExpired);
        if (!Objects.equals(session.userId(), expectedUserId)
            || !Objects.equals(session.projectId(), expectedProjectId)
            || !Objects.equals(session.memberId(), expectedMemberId)
            || !Objects.equals(session.memberAuthVersion(), expectedMemberAuthVersion)) {
            workspaceSessions.revokeById(session.id(), now);
            throw sessionStale();
        }
        return validateSession(
            session,
            requiredPermission,
            () -> workspaceSessions.revokeById(session.id(), now)
        );
    }

    private WorkspaceAccessContext validateSession(
        WorkspaceSession session,
        ProjectPermission requiredPermission,
        Runnable staleSessionRevocation
    ) {
        ProjectMembership member;
        try {
            UserAccount account = requireActiveUser(session.userId());
            projectAccess.requireAccessibleProject(session.userId(), session.projectId());
            requireActiveProjectSpace(session.projectId());
            reconcileLiveInternalMember(account, session.projectId(), session.userId());
            member = membershipGuard.requireActive(session.projectId(), session.userId());
            requireExpectedMemberType(account, member);
        } catch (BusinessException exception) {
            staleSessionRevocation.run();
            throw sessionStale();
        }
        if (member == null
            || !Objects.equals(session.projectId(), member.projectId())
            || !Objects.equals(session.userId(), member.userId())
            || !Objects.equals(session.memberId(), member.id())
            || !Objects.equals(session.memberAuthVersion(), member.authVersion())) {
            staleSessionRevocation.run();
            throw sessionStale();
        }
        var effectivePermissions = projectRoles.findEffectivePermissions(session.projectId(), member.id());
        boolean allowed = requiredPermission != null
            && effectivePermissions != null
            && effectivePermissions.stream().anyMatch(permission -> permission.covers(requiredPermission));
        if (!allowed) {
            throw new BusinessException(
                "COLLAB_ACTION_FORBIDDEN",
                "当前项目角色无权执行此操作，请联系项目负责人",
                HttpStatus.FORBIDDEN
            );
        }
        return new WorkspaceAccessContext(
            session.id(),
            session.userId(),
            session.projectId(),
            member.id(),
            member.memberType(),
            member.authVersion(),
            session.expiresAt()
        );
    }

    public WorkspaceAccessContext requireResourceProject(
        WorkspaceAccessContext context,
        Long resourceProjectId
    ) {
        if (context == null || !Objects.equals(context.projectId(), resourceProjectId)) {
            throw new BusinessException(
                "COLLAB_RESOURCE_NOT_FOUND",
                "目标资源不存在或已无权访问",
                HttpStatus.NOT_FOUND
            );
        }
        return context;
    }

    private UserAccount requireActiveUser(Long userId) {
        UserAccount account = userAccounts.findById(userId)
            .orElseThrow(WorkspaceAccessService::sessionStale);
        if (!"ACTIVE".equalsIgnoreCase(account.status())) {
            throw sessionStale();
        }
        return account;
    }

    private void requireActiveProjectSpace(Long projectId) {
        ProjectSpace space = projectSpaces.findByProjectId(projectId)
            .orElseThrow(WorkspaceAccessService::sessionStale);
        if (space.status() != ProjectSpace.Status.ACTIVE) {
            throw sessionStale();
        }
    }

    private void reconcileLiveInternalMember(UserAccount account, Long projectId, Long userId) {
        if (account.accountType() != UserAccountType.COMPANY) {
            return;
        }
        if (teamReconciliation.reconcileMemberCommitted(projectId, userId).authorizationChanged()) {
            throw sessionStale();
        }
    }

    private void requireExpectedMemberType(UserAccount account, ProjectMembership member) {
        ProjectMembership.MemberType expected = account.accountType() == UserAccountType.COLLAB_EXTERNAL
            ? ProjectMembership.MemberType.EXTERNAL
            : ProjectMembership.MemberType.INTERNAL;
        if (member.memberType() != expected) {
            throw sessionStale();
        }
    }

    private static BusinessException sessionExpired() {
        return new BusinessException(
            "COLLAB_SESSION_EXPIRED",
            "工作区会话不存在或已过期，请重新进入项目",
            HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException sessionStale() {
        return new BusinessException(
            "COLLAB_SESSION_STALE",
            "项目成员或权限已变化，请重新进入项目",
            HttpStatus.UNAUTHORIZED
        );
    }
}
