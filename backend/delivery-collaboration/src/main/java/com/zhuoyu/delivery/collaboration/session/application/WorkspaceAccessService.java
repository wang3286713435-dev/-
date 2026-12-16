package com.zhuoyu.delivery.collaboration.session.application;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.WorkspaceSession;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.ArchivedProjectReadRepository;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class WorkspaceAccessService {

    static final Duration WORKSPACE_TTL = Duration.ofMinutes(30);
    static final Duration WORKSPACE_SLIDE_INTERVAL = Duration.ofMinutes(5);

    private final JdbcWorkspaceSessionRepository workspaceSessions;
    private final WebSessionStore webSessions;
    private final UserAccountRepository userAccounts;
    private final ProjectAccessApplicationService projectAccess;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectTeamReconciliationService teamReconciliation;
    private final ProjectMembershipGuard membershipGuard;
    private final ProjectMembershipRepository memberships;
    private final ProjectRoleRepository projectRoles;
    private final BoundWorkspaceIdentityProvider boundIdentityProvider;
    private final ArchivedProjectReadRepository archivedProjectReads;
    private final CollaborationTokenCodec tokenCodec;
    private final Clock clock;

    public WorkspaceAccessService(
        JdbcWorkspaceSessionRepository workspaceSessions,
        WebSessionStore webSessions,
        UserAccountRepository userAccounts,
        ProjectAccessApplicationService projectAccess,
        ProjectSpaceRepository projectSpaces,
        ProjectTeamReconciliationService teamReconciliation,
        ProjectMembershipGuard membershipGuard,
        ProjectMembershipRepository memberships,
        ProjectRoleRepository projectRoles,
        BoundWorkspaceIdentityProvider boundIdentityProvider,
        ArchivedProjectReadRepository archivedProjectReads,
        CollaborationTokenCodec tokenCodec,
        Clock clock
    ) {
        this.workspaceSessions = workspaceSessions;
        this.webSessions = webSessions;
        this.userAccounts = userAccounts;
        this.projectAccess = projectAccess;
        this.projectSpaces = projectSpaces;
        this.teamReconciliation = teamReconciliation;
        this.membershipGuard = membershipGuard;
        this.memberships = memberships;
        this.projectRoles = projectRoles;
        this.boundIdentityProvider = boundIdentityProvider;
        this.archivedProjectReads = archivedProjectReads;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
    }

    public WorkspaceAccessContext requireBoundAccess(
        String webSessionId,
        Long expectedUserId,
        Long expectedAccountAuthVersion,
        Long requestedProjectId,
        ProjectPermission requiredPermission
    ) {
        Instant now = clock.instant();
        if (webSessionId == null || webSessionId.isBlank()) {
            throw sessionExpired();
        }
        WebSession rootSession = webSessions.findActive(webSessionId)
            .filter(session -> validRootSession(
                session,
                expectedUserId,
                expectedAccountAuthVersion,
                now
            ))
            .orElse(null);
        if (rootSession == null) {
            workspaceSessions.revokeActiveForWebSession(webSessionId, now);
            throw sessionExpired();
        }
        WorkspaceSession session = workspaceSessions.findActiveBound(
            webSessionId,
            expectedUserId,
            expectedAccountAuthVersion,
            requestedProjectId,
            now
        ).orElseThrow(WorkspaceAccessService::sessionExpired);
        return validateSession(
            session,
            requiredPermission,
            () -> workspaceSessions.revokeById(session.id(), now),
            rootSession.expiresAt(),
            now
        );
    }

    public WorkspaceAccessContext requireAccess(
        Long requestedProjectId,
        String rawToken,
        ProjectPermission requiredPermission
    ) {
        return requireAccessInternal(requestedProjectId, rawToken, requiredPermission);
    }

    /**
     * Revalidates the bound account, project and membership without consulting
     * the legacy collaboration-role projection. Callers must immediately apply
     * a DataHub-owned capability check before returning business data.
     */
    public WorkspaceAccessContext requireProjectAccess(
        Long requestedProjectId,
        String rawToken
    ) {
        return requireAccessInternal(requestedProjectId, rawToken, null);
    }

    /**
     * Allows existing internal members to read historical collaboration data after a project is
     * archived. It deliberately bypasses reconciliation and active-project capabilities only for
     * this read result; every mutating endpoint continues to use {@link #requireProjectAccess}.
     */
    public WorkspaceProjectReadAccess requireProjectReadAccess(
        Long requestedProjectId,
        String rawToken
    ) {
        var boundIdentity = boundIdentityProvider.current();
        if (boundIdentity.isPresent()) {
            BoundWorkspaceIdentityProvider.Identity identity = boundIdentity.orElseThrow();
            return requireBoundProjectReadAccess(
                identity.webSessionId(),
                identity.userId(),
                identity.accountAuthVersion(),
                requestedProjectId
            );
        }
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
        return validateProjectReadSession(
            session,
            () -> workspaceSessions.revoke(tokenDigest, now),
            null,
            now
        );
    }

    private WorkspaceProjectReadAccess requireBoundProjectReadAccess(
        String webSessionId,
        Long expectedUserId,
        Long expectedAccountAuthVersion,
        Long requestedProjectId
    ) {
        Instant now = clock.instant();
        if (webSessionId == null || webSessionId.isBlank()) {
            throw sessionExpired();
        }
        WebSession rootSession = webSessions.findActive(webSessionId)
            .filter(session -> validRootSession(
                session,
                expectedUserId,
                expectedAccountAuthVersion,
                now
            ))
            .orElse(null);
        if (rootSession == null) {
            workspaceSessions.revokeActiveForWebSession(webSessionId, now);
            throw sessionExpired();
        }
        WorkspaceSession session = workspaceSessions.findActiveBound(
            webSessionId,
            expectedUserId,
            expectedAccountAuthVersion,
            requestedProjectId,
            now
        ).orElseThrow(WorkspaceAccessService::sessionExpired);
        return validateProjectReadSession(
            session,
            () -> workspaceSessions.revokeById(session.id(), now),
            rootSession.expiresAt(),
            now
        );
    }

    @org.springframework.beans.factory.annotation.Value("${delivery.authorization.simple-project-membership:false}")
    private boolean simpleProjectMembership;

    private WorkspaceProjectReadAccess validateProjectReadSession(
        WorkspaceSession session,
        Runnable staleSessionRevocation,
        Instant rootExpiresAt,
        Instant now
    ) {
        if (simpleProjectMembership || !archivedProjectReads.isArchivedInternalProjectMember(
            session.projectId(),
            session.userId()
        )) {
            return new WorkspaceProjectReadAccess(
                validateSession(session, null, staleSessionRevocation, rootExpiresAt, now),
                false
            );
        }
        ProjectMembership member;
        try {
            UserAccount account = requireActiveUser(session.userId());
            if (session.accountAuthVersion() != null
                && !Objects.equals(session.accountAuthVersion(), account.authVersion())) {
                throw sessionStale();
            }
            requireActiveProjectSpace(session.projectId());
            member = memberships.findByProjectAndId(session.projectId(), session.memberId())
                .filter(ProjectMembership::isActive)
                .orElseThrow(WorkspaceAccessService::sessionStale);
            requireExpectedMemberType(account, member);
        } catch (BusinessException exception) {
            staleSessionRevocation.run();
            throw sessionStale();
        }
        if (!Objects.equals(session.projectId(), member.projectId())
            || !Objects.equals(session.userId(), member.userId())
            || !Objects.equals(session.memberId(), member.id())
            || !Objects.equals(session.memberAuthVersion(), member.authVersion())) {
            staleSessionRevocation.run();
            throw sessionStale();
        }
        Instant effectiveExpiresAt = slideWorkspaceIfNeeded(session, rootExpiresAt, now);
        return new WorkspaceProjectReadAccess(
            new WorkspaceAccessContext(
                session.id(),
                session.userId(),
                session.projectId(),
                member.id(),
                member.memberType(),
                member.authVersion(),
                effectiveExpiresAt
            ),
            true
        );
    }

    private WorkspaceAccessContext requireAccessInternal(
        Long requestedProjectId,
        String rawToken,
        ProjectPermission requiredPermission
    ) {
        var boundIdentity = boundIdentityProvider.current();
        if (boundIdentity.isPresent()) {
            BoundWorkspaceIdentityProvider.Identity identity = boundIdentity.orElseThrow();
            return requireBoundAccess(
                identity.webSessionId(),
                identity.userId(),
                identity.accountAuthVersion(),
                requestedProjectId,
                requiredPermission
            );
        }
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
            () -> workspaceSessions.revoke(tokenDigest, now),
            null,
            now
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
            () -> workspaceSessions.revokeById(session.id(), now),
            null,
            now
        );
    }

    private WorkspaceAccessContext validateSession(
        WorkspaceSession session,
        ProjectPermission requiredPermission,
        Runnable staleSessionRevocation,
        Instant rootExpiresAt,
        Instant now
    ) {
        ProjectMembership member;
        try {
            UserAccount account = requireActiveUser(session.userId());
            if (session.accountAuthVersion() != null
                && !Objects.equals(session.accountAuthVersion(), account.authVersion())) {
                throw sessionStale();
            }
            requireActiveProjectSpace(session.projectId());
            reconcileLiveInternalMember(account, session.projectId(), session.userId());
            projectAccess.requireAccessibleProject(session.userId(), session.projectId());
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
        if (requiredPermission != null) {
            var effectivePermissions = projectRoles.findEffectivePermissions(session.projectId(), member.id());
            boolean allowed = effectivePermissions != null
                && effectivePermissions.stream().anyMatch(permission -> permission.covers(requiredPermission));
            if (!allowed) {
                throw new BusinessException(
                    "COLLAB_ACTION_FORBIDDEN",
                    "当前项目角色无权执行此操作，请联系项目负责人",
                    HttpStatus.FORBIDDEN
                );
            }
        }
        Instant effectiveExpiresAt = slideWorkspaceIfNeeded(session, rootExpiresAt, now);
        return new WorkspaceAccessContext(
            session.id(),
            session.userId(),
            session.projectId(),
            member.id(),
            member.memberType(),
            member.authVersion(),
            effectiveExpiresAt
        );
    }

    private Instant slideWorkspaceIfNeeded(
        WorkspaceSession session,
        Instant rootExpiresAt,
        Instant now
    ) {
        Instant candidate = now.plus(WORKSPACE_TTL);
        Instant target = rootExpiresAt != null && rootExpiresAt.isBefore(candidate)
            ? rootExpiresAt
            : candidate;
        if (session.expiresAt().isBefore(target.minus(WORKSPACE_SLIDE_INTERVAL))
            && target.isAfter(session.expiresAt())) {
            if (!workspaceSessions.extendIfActive(session.id(), target, now)) {
                throw sessionExpired();
            }
            return target;
        }
        return session.expiresAt();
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

    private static boolean validRootSession(
        WebSession session,
        Long expectedUserId,
        Long expectedAccountAuthVersion,
        Instant now
    ) {
        return WebSession.ACTIVE.equals(session.status())
            && session.expiresAt().isAfter(now)
            && Objects.equals(session.userId(), expectedUserId)
            && Objects.equals(session.accountAuthVersion(), expectedAccountAuthVersion);
    }

    private static BusinessException sessionStale() {
        return new BusinessException(
            "COLLAB_SESSION_STALE",
            "项目成员或权限已变化，请重新进入项目",
            HttpStatus.UNAUTHORIZED
        );
    }
}
