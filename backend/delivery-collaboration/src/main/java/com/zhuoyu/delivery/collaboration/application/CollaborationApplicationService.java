package com.zhuoyu.delivery.collaboration.application;

import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ExchangeRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.WorkspaceSessionResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.BoundWorkspaceResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ProjectContextResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerBootstrapResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionGrant;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionRequest;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamWriteGuard;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService;
import com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationService;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLaunchTicketRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcViewerSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.ArchivedProjectReadRepository;
import com.zhuoyu.delivery.collaboration.session.domain.LaunchTicket;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.ViewerSession;
import com.zhuoyu.delivery.collaboration.session.domain.WorkspaceSession;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository.LightweightJobRecord;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CollaborationApplicationService {

    private static final Duration LAUNCH_TTL = Duration.ofSeconds(60);
    private static final Duration WORKSPACE_TTL = Duration.ofMinutes(30);
    private static final Duration WORKSPACE_SLIDE_INTERVAL = Duration.ofMinutes(5);
    private static final Duration VIEWER_TTL = Duration.ofMinutes(10);
    private static final Pattern CONVERSATION_PUBLIC_ID = Pattern.compile("cnv_[0-9a-f]{32}");
    private static final Set<String> PROJECT_CONTEXT_CENTRAL_PERMISSIONS = Set.of(
        "TEAM:VIEW:PROJECT",
        "CHAT:VIEW:PROJECT",
        "CHAT:SEND:PROJECT",
        "CHAT:MENTION:PROJECT"
    );

    private final SecurityPrincipalAccessor principalAccessor;
    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway projectAuthorization;
    private final UserAccountRepository userAccounts;
    private final WebSessionStore webSessions;
    private final LightweightJobRepository jobs;
    private final RevisionPreviewSourceService revisionSources;
    private final JdbcLaunchTicketRepository launchTickets;
    private final JdbcWorkspaceSessionRepository workspaceSessions;
    private final JdbcViewerSessionRepository viewerSessions;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectSpaceInitializationService projectSpaceInitialization;
    private final ProjectTeamReconciliationService teamReconciliation;
    private final ProjectTeamWriteGuard teamWriteGuard;
    private final ProjectMembershipGuard membershipGuard;
    private final ProjectRoleRepository projectRoles;
    private final BoundWorkspaceIdentityProvider boundIdentityProvider;
    private final ArchivedProjectReadRepository archivedProjectReads;
    private final CollaborationMessagingFeatureGate messagingFeatureGate;
    private final CollaborationMessagingService messagingService;
    private final CollaborationBoundWorkspaceTransactionService boundWorkspaceTransactions;
    private final CollaborationTokenCodec tokenCodec;
    private final CollaborationProperties properties;
    private final Clock clock;
    private final ProjectAuditService audit;

    public CollaborationApplicationService(
        SecurityPrincipalAccessor principalAccessor,
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway projectAuthorization,
        UserAccountRepository userAccounts,
        WebSessionStore webSessions,
        LightweightJobRepository jobs,
        RevisionPreviewSourceService revisionSources,
        JdbcLaunchTicketRepository launchTickets,
        JdbcWorkspaceSessionRepository workspaceSessions,
        JdbcViewerSessionRepository viewerSessions,
        ProjectSpaceRepository projectSpaces,
        ProjectSpaceInitializationService projectSpaceInitialization,
        ProjectTeamReconciliationService teamReconciliation,
        ProjectTeamWriteGuard teamWriteGuard,
        ProjectMembershipGuard membershipGuard,
        ProjectRoleRepository projectRoles,
        BoundWorkspaceIdentityProvider boundIdentityProvider,
        ArchivedProjectReadRepository archivedProjectReads,
        CollaborationMessagingFeatureGate messagingFeatureGate,
        CollaborationMessagingService messagingService,
        CollaborationBoundWorkspaceTransactionService boundWorkspaceTransactions,
        CollaborationTokenCodec tokenCodec,
        CollaborationProperties properties,
        Clock clock,
        ProjectAuditService audit
    ) {
        this.principalAccessor = principalAccessor;
        this.projectAccess = projectAccess;
        this.projectAuthorization = projectAuthorization;
        this.userAccounts = userAccounts;
        this.webSessions = webSessions;
        this.jobs = jobs;
        this.revisionSources = revisionSources;
        this.launchTickets = launchTickets;
        this.workspaceSessions = workspaceSessions;
        this.viewerSessions = viewerSessions;
        this.projectSpaces = projectSpaces;
        this.projectSpaceInitialization = projectSpaceInitialization;
        this.teamReconciliation = teamReconciliation;
        this.teamWriteGuard = teamWriteGuard;
        this.membershipGuard = membershipGuard;
        this.projectRoles = projectRoles;
        this.boundIdentityProvider = boundIdentityProvider;
        this.archivedProjectReads = archivedProjectReads;
        this.messagingFeatureGate = messagingFeatureGate;
        this.messagingService = messagingService;
        this.boundWorkspaceTransactions = boundWorkspaceTransactions;
        this.tokenCodec = tokenCodec;
        this.properties = properties;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public LaunchResponse createLaunchTicket(Long projectId, LaunchRequest request) {
        var principal = principalAccessor.requireCurrentPrincipal();
        requireSessionBoundLaunch(principal.sessionId(), principal.authVersion());
        if (!webSessions.claimIfActive(
            principal.sessionId(),
            principal.userId(),
            principal.authVersion(),
            clock.instant()
        )) {
            throw expiredRootSession();
        }
        projectAccess.requireAccessibleProject(principal.userId(), projectId);
        projectAuthorization.requireAllowed(
            principal.userId(),
            projectId,
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        );
        IssuedLaunch issued = issueLaunch(
            principal.sessionId(),
            principal.userId(),
            principal.authVersion(),
            projectId,
            request
        );
        return new LaunchResponse(publicBaseUrl() + "/launch#launchId=" + issued.launchId(), issued.expiresAt());
    }

    public IssuedLaunch issueLaunchForVerifiedUser(Long userId, Long projectId, LaunchRequest request) {
        throw new BusinessException("FEATURE_DISABLED", "当前功能未开放", HttpStatus.FORBIDDEN);
    }

    public String validateLaunchTarget(Long projectId, String target, Long jobId) {
        return resolveLaunchTarget(projectId, target, jobId).targetPath();
    }

    public ResolvedLaunchTarget resolveLaunchTarget(Long projectId, String target, Long jobId) {
        String normalized = target == null ? "" : target.trim().toUpperCase(Locale.ROOT);
        if ("BIM".equals(normalized) || "BIM_VIEWER".equals(normalized)) {
            Long resolvedJobId = jobId == null ? latestReadyJobId(projectId) : jobId;
            if (jobId != null) {
                requireReadyJob(projectId, resolvedJobId);
            }
            return new ResolvedLaunchTarget("BIM", resolvedJobId, "/p/" + projectId + "/bim?jobId=" + resolvedJobId);
        }
        if ("HOME".equals(normalized) || "PROJECT_HOME".equals(normalized)) {
            return new ResolvedLaunchTarget("HOME", null, "/p/" + projectId + "/overview");
        }
        throw new BusinessException("COLLABORATION_TARGET_INVALID", "不支持的协同跳转目标", HttpStatus.BAD_REQUEST);
    }

    public ResolvedLaunchTarget resolveStoredLaunchTarget(
        Long projectId,
        String target,
        Long jobId,
        String targetPath
    ) {
        String normalized = target == null ? "" : target.trim().toUpperCase(Locale.ROOT);
        if (!"MESSAGES".equals(normalized)) {
            return resolveLaunchTarget(projectId, target, jobId);
        }
        String prefix = "/p/" + projectId + "/messages?conversationId=";
        if (jobId != null || targetPath == null || !targetPath.startsWith(prefix)) {
            throw new BusinessException(
                "COLLABORATION_TARGET_INVALID",
                "不支持的协同跳转目标",
                HttpStatus.BAD_REQUEST
            );
        }
        String conversationId = targetPath.substring(prefix.length());
        if (!CONVERSATION_PUBLIC_ID.matcher(conversationId).matches()) {
            throw new BusinessException(
                "COLLABORATION_TARGET_INVALID",
                "不支持的协同跳转目标",
                HttpStatus.BAD_REQUEST
            );
        }
        return new ResolvedLaunchTarget("MESSAGES", null, prefix + conversationId);
    }

    public WorkspaceAuthorization requireProjectAdminWorkspace(Long projectId, String sessionToken) {
        ValidatedContext context = requireWorkspace(projectId, sessionToken);
        teamWriteGuard.requireManager(context.session().userId(), projectId);
        return new WorkspaceAuthorization(
            context.session().userId(),
            context.project(),
            context.session().expiresAt()
        );
    }

    public ProjectDirectoryWorkspaceAuthorization requireProjectDirectoryWorkspace(
        Long projectId,
        String sessionToken
    ) {
        ValidatedContext context = requireWorkspace(projectId, sessionToken);
        return new ProjectDirectoryWorkspaceAuthorization(
            context.session().userId(),
            context.member().id(),
            context.member().memberType(),
            context.project(),
            context.session().expiresAt()
        );
    }

    public WorkspaceSessionResponse exchange(ExchangeRequest request) {
        if (request == null || !hasText(request.launchId())) {
            throw invalidLaunch();
        }
        Instant now = clock.instant();
        LaunchTicket launch = launchTickets
            .consume(new TokenDigest(tokenCodec.sha256(request.launchId())), now)
            .orElseThrow(this::invalidLaunch);
        WorkspacePrerequisites prerequisites;
        try {
            prerequisites = requireWorkspaceEntry(launch.userId(), launch.projectId());
        } catch (BusinessException exception) {
            throw invalidLaunch();
        }
        return issueWorkspaceSession(prerequisites, launch.targetPath(), now);
    }

    public WorkspaceSessionResponse enterProject(Long userId, Long projectId) {
        try {
            WorkspacePrerequisites prerequisites = requireWorkspaceEntry(userId, projectId);
            return issueWorkspaceSession(
                prerequisites,
                "/p/" + projectId + "/overview",
                clock.instant()
            );
        } catch (BusinessException exception) {
            throw invalidWorkspace();
        }
    }

    public BoundWorkspaceResponse enterBoundProject(
        CollaborationWebAuthDtos.LobbyUser lobbyUser,
        Long projectId
    ) {
        return enterBoundProjectInternal(
            lobbyUser,
            projectId,
            "/p/" + projectId + "/overview",
            true,
            true
        );
    }

    public BoundWorkspaceResponse enterBoundProject(
        CollaborationWebAuthDtos.LobbyUser lobbyUser,
        Long projectId,
        String targetPath
    ) {
        return enterBoundProjectInternal(
            lobbyUser,
            projectId,
            targetPath,
            archivedMessagesTarget(projectId, targetPath),
            true
        );
    }

    /**
     * Joins the launch-ticket transaction without starting an independent
     * member-reconciliation transaction. The caller already owns the atomic
     * ticket/lobby/workspace/CSRF transaction, so reconciliation must use that
     * same connection to avoid parent/child self-locks and pool starvation.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public BoundWorkspaceResponse enterBoundProjectAtomically(
        CollaborationWebAuthDtos.LobbyUser lobbyUser,
        Long projectId,
        String targetPath
    ) {
        return enterBoundProjectInternal(
            lobbyUser,
            projectId,
            targetPath,
            archivedMessagesTarget(projectId, targetPath),
            false
        );
    }

    private BoundWorkspaceResponse enterBoundProjectInternal(
        CollaborationWebAuthDtos.LobbyUser lobbyUser,
        Long projectId,
        String targetPath,
        boolean allowArchivedMessagesFallback,
        boolean committedReconciliation
    ) {
        Instant now = clock.instant();
        if (lobbyUser == null
            || lobbyUser.accountType() != UserAccountType.COMPANY
            || !hasText(lobbyUser.webSessionId())
            || lobbyUser.accountAuthVersion() == null
            || lobbyUser.expiresAt() == null
            || !lobbyUser.expiresAt().isAfter(now)
            || !validBoundTargetPath(projectId, targetPath)) {
            throw invalidWorkspace();
        }
        boolean simpleMembership = projectAuthorization.usesSimpleProjectMembership();
        try {
            if (!webSessions.claimIfActive(
                lobbyUser.webSessionId(),
                lobbyUser.userId(),
                lobbyUser.accountAuthVersion(),
                now
            )) {
                throw invalidWorkspace();
            }
            UserAccount account = requireActiveUser(lobbyUser.userId());
            if (account.accountType() != UserAccountType.COMPANY
                || !Objects.equals(account.authVersion(), lobbyUser.accountAuthVersion())) {
                throw invalidWorkspace();
            }
            boolean archivedFallback = false;
            try {
                requireWorkspaceEntry(
                    account,
                    projectId,
                    committedReconciliation
                );
            } catch (BusinessException activeEntryFailure) {
                if (simpleMembership) {
                    // Reconciliation must run first so removed members lose existing workspaces.
                    // The central decision then distinguishes project denial from session failure.
                    projectAuthorization.requireAllowed(account.id(), projectId, "COLLAB:ENTER:PROJECT", "PROJECT");
                    throw activeEntryFailure;
                }
                if (!allowArchivedMessagesFallback) {
                    throw activeEntryFailure;
                }
                messagingFeatureGate.requireEnabled();
                requireArchivedMessageWorkspaceEntry(account, projectId);
                archivedFallback = true;
            }
            var command = new CollaborationBoundWorkspaceTransactionService.EntryCommand(
                lobbyUser,
                projectId,
                targetPath,
                !simpleMembership && (allowArchivedMessagesFallback || archivedFallback)
            );
            try {
                return committedReconciliation
                    ? boundWorkspaceTransactions.enterPrepared(command)
                    : boundWorkspaceTransactions.enterAtomically(command);
            } catch (BusinessException finalEntryFailure) {
                if (simpleMembership) {
                    // Membership can be revoked between preparation and the final locked check.
                    projectAuthorization.requireAllowed(account.id(), projectId, "COLLAB:ENTER:PROJECT", "PROJECT");
                }
                throw finalEntryFailure;
            }
        } catch (BusinessException exception) {
            if ("FEATURE_DISABLED".equals(exception.getCode())
                || (simpleMembership && exception.getStatus() == HttpStatus.FORBIDDEN
                    && List.of("CORE_PROJECT_PERMISSION_FORBIDDEN", "CORE_PROJECT_ACCESS_DENIED_BY_EXCEPTION",
                        "CORE_PERMISSION_DENIED_BY_EXCEPTION", "CORE_ACCOUNT_INACTIVE").contains(exception.getCode()))) {
                throw exception;
            }
            throw invalidWorkspace();
        }
    }

    private WorkspacePrerequisites requireArchivedMessageWorkspaceEntry(
        UserAccount account,
        Long projectId
    ) {
        if (account.accountType() != UserAccountType.COMPANY) {
            throw invalidWorkspace();
        }
        var archived = archivedProjectReads.findArchivedMessageWorkspace(projectId, account.id())
            .orElseThrow(this::invalidWorkspace);
        return archivedWorkspacePrerequisites(account, projectId, archived);
    }

    private WorkspacePrerequisites archivedWorkspacePrerequisites(
        UserAccount account,
        Long projectId,
        ArchivedProjectReadRepository.ArchivedMessageWorkspace archived
    ) {
        if (!Objects.equals(archived.projectId(), projectId)
            || archived.memberId() == null
            || archived.memberAuthVersion() <= 0
            || !hasText(archived.projectCode())
            || !hasText(archived.projectName())
            || archived.roleId() == null
            || !hasText(archived.roleCode())
            || !hasText(archived.roleName())) {
            throw invalidWorkspace();
        }
        var project = new AccessibleProject(
            archived.projectId(),
            archived.projectCode(),
            archived.projectName(),
            null,
            "ARCHIVED",
            null,
            archived.roleCode(),
            archived.roleName()
        );
        var member = new ProjectMembership(
            archived.memberId(),
            archived.projectId(),
            account.id(),
            null,
            ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE,
            archived.memberAuthVersion(),
            null,
            null
        );
        ProjectRole.Type roleType;
        try {
            roleType = ProjectRole.Type.valueOf(archived.roleType());
        } catch (RuntimeException invalidRoleType) {
            throw invalidWorkspace();
        }
        var role = new ProjectRole(
            archived.roleId(),
            archived.projectId(),
            archived.roleCode(),
            archived.roleName(),
            archived.roleDescription(),
            roleType,
            ProjectRole.Status.ACTIVE
        );
        return new WorkspacePrerequisites(
            account.id(),
            account.authVersion(),
            project,
            member,
            role
        );
    }

    private boolean archivedMessagesTarget(Long projectId, String targetPath) {
        return projectId != null && archivedMessagesPath(projectId).equals(targetPath);
    }

    private String archivedMessagesPath(Long projectId) {
        return "/p/" + projectId + "/messages";
    }

    private boolean validBoundTargetPath(Long projectId, String targetPath) {
        if (projectId == null || !hasText(targetPath)) {
            return false;
        }
        String expectedPrefix = "/p/" + projectId + "/";
        return targetPath.startsWith(expectedPrefix)
            && !targetPath.contains("\\")
            && !targetPath.contains("\r")
            && !targetPath.contains("\n");
    }

    public ProjectContextResponse requireContext(Long projectId, String sessionToken) {
        ValidatedContext context = requireContextWorkspace(projectId, sessionToken);
        boolean archived = "ARCHIVED".equals(context.project().status());
        var effectivePermissions = archived
            ? java.util.List.<com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission>of()
            : projectRoles.findEffectivePermissions(projectId, context.member().id());
        var permissions = archived
            ? java.util.List.of("CHAT:VIEW:PROJECT")
            : projectContextPermissions(context, effectivePermissions);
        var readyModels = !archived
            && context.member().memberType() == ProjectMembership.MemberType.INTERNAL
            && hasActionPermission(effectivePermissions, "BIM", "VIEW", DataScope.PROJECT)
            ? jobs.findReadyModels(java.util.List.of(projectId)).stream()
                .filter(model -> projectId.equals(model.projectId()))
                .filter(model -> "READY".equalsIgnoreCase(model.status()))
                .filter(model -> Boolean.TRUE.equals(model.viewerAvailable()))
                .filter(model -> model.jobId() != null)
                .map(model -> new CollaborationDtos.ProjectReadyModel(model.jobId(), model.fileName()))
                .toList()
            : java.util.List.<CollaborationDtos.ProjectReadyModel>of();
        return new ProjectContextResponse(
            context.project().id(),
            context.project().code(),
            context.project().name(),
            projectAuthorization.usesSimpleProjectMembership() ? context.project().roleCode() : context.role().code(),
            projectAuthorization.usesSimpleProjectMembership()
                ? ("SUPER_ADMIN".equals(context.project().roleCode()) ? "管理员" : "项目成员") : context.role().name(),
            permissions,
            readyModels.isEmpty() ? null : readyModels.getFirst().jobId(),
            readyModels,
            context.session().expiresAt(),
            archived,
            archived
        );
    }

    private java.util.List<String> projectContextPermissions(
        ValidatedContext context,
        java.util.List<com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission> localPermissions
    ) {
        LinkedHashSet<String> permissions = new LinkedHashSet<>();
        boolean internalMember = context.member().memberType() == ProjectMembership.MemberType.INTERNAL;
        localPermissions.stream()
            .map(permission -> permission.moduleCode() + ":" + permission.actionCode() + ":" + permission.dataScope())
            .filter(permission -> !permission.startsWith("CHAT:")
                && (!internalMember || !permission.startsWith("TEAM:")))
            .forEach(permissions::add);
        if (internalMember) {
            projectAuthorization.listEffectivePermissions(
                context.session().userId(),
                context.project().id()
            ).stream()
                .filter(grant -> PROJECT_CONTEXT_CENTRAL_PERMISSIONS.contains(grant.code()))
                .filter(grant -> !grant.code().startsWith("CHAT:") || messagingFeatureGate.isEnabled())
                .filter(grant -> grant.dataScopes().stream().anyMatch(
                    scope -> "PROJECT".equalsIgnoreCase(scope)
                ))
                .map(grant -> grant.code().toUpperCase(Locale.ROOT))
                .sorted()
                .forEach(permissions::add);
        }
        return java.util.List.copyOf(permissions);
    }

    public void requireWorkspacePermission(
        Long projectId,
        String sessionToken,
        String moduleCode,
        String actionCode
    ) {
        requireActionPermission(requireWorkspace(projectId, sessionToken), moduleCode, actionCode, null);
    }

    public void requireWorkspacePermission(
        Long projectId,
        String sessionToken,
        String moduleCode,
        String actionCode,
        DataScope requiredScope
    ) {
        requireActionPermission(requireWorkspace(projectId, sessionToken), moduleCode, actionCode, requiredScope);
    }

    @Transactional
    public ViewerSessionGrant createViewerSession(
        Long projectId,
        String sessionToken,
        ViewerSessionRequest request
    ) {
        ValidatedContext context = requireWorkspace(projectId, sessionToken);
        if (context.member().memberType() != ProjectMembership.MemberType.INTERNAL) {
            requireActionPermission(context, "BIM", "VIEW", null);
            throw new BusinessException(
                "COLLABORATION_EXTERNAL_RESOURCE_SCOPE_REQUIRED",
                "外部成员需获得明确的模型授权后才能查看 BIM",
                HttpStatus.FORBIDDEN
            );
        }
        requireActionPermission(context, "BIM", "VIEW", DataScope.PROJECT);
        if (request == null || request.jobId() == null) {
            throw new BusinessException("COLLABORATION_JOB_REQUIRED", "jobId 不能为空", HttpStatus.BAD_REQUEST);
        }
        LightweightJobRecord job = requireReadyJob(projectId, request.jobId());
        ViewerRevisionBinding revisionBinding = requireViewerRevisionBinding(job);
        Instant now = clock.instant();
        Instant expiresAt = earlier(now.plus(VIEWER_TTL), context.session().expiresAt());
        String handle = tokenCodec.randomToken();
        String cookieValue = tokenCodec.randomToken();
        viewerSessions.insert(new ViewerSession.New(
            new TokenDigest(tokenCodec.sha256(handle)),
            new TokenDigest(tokenCodec.sha256(cookieValue)),
            context.session().id(),
            context.session().userId(),
            projectId,
            context.member().id(),
            context.member().authVersion(),
            job.id(),
            revisionBinding.revisionId(),
            revisionBinding.checksum(),
            job.lightweightName(),
            expiresAt
        ));
        String basePath = "/api/collaboration/viewer-assets/" + handle;
        ViewerBootstrapResponse bootstrap = new ViewerBootstrapResponse(
            handle,
            job.id(),
            null,
            basePath + "/model/root.glt",
            basePath + "/static/ThreeJsEngine",
            tokenCodec.randomToken(),
            expiresAt
        );
        audit.record(
            projectId,
            context.session().userId(),
            ProjectAuditService.Action.VIEWER_SESSION_CREATE,
            ProjectAuditService.Target.MODEL_JOB,
            job.id()
        );
        return new ViewerSessionGrant(
            bootstrap,
            cookieValue,
            basePath + "/",
            Duration.between(now, expiresAt)
        );
    }

    public AuthorizedViewerAsset authorizeViewerAsset(String handle, String cookieValue) {
        if (!hasText(handle) || !hasText(cookieValue)) {
            throw invalidViewerSession();
        }
        ViewerSession viewer = viewerSessions
            .findActive(new TokenDigest(tokenCodec.sha256(handle)), clock.instant())
            .orElseThrow(this::invalidViewerSession);
        if (!tokenCodec.matchesHash(cookieValue, viewer.cookieDigest().value())) {
            throw invalidViewerSession();
        }
        try {
            WorkspaceSession sourceWorkspace = workspaceSessions
                .findActiveById(viewer.workspaceSessionId(), clock.instant())
                .orElseThrow(this::invalidViewerSession);
            if (!Objects.equals(sourceWorkspace.userId(), viewer.userId())
                || !Objects.equals(sourceWorkspace.projectId(), viewer.projectId())
                || !Objects.equals(sourceWorkspace.memberId(), viewer.memberId())
                || !Objects.equals(sourceWorkspace.memberAuthVersion(), viewer.memberAuthVersion())) {
                throw invalidViewerSession();
            }
            UserAccount account = requireActiveUser(viewer.userId());
            AccessibleProject project = projectAccess.requireAccessibleProject(viewer.userId(), viewer.projectId());
            requireActiveProjectSpace(viewer.projectId());
            reconcileLiveInternalMember(account, viewer.projectId(), viewer.userId());
            ProjectMembership member = membershipGuard.requireActive(viewer.projectId(), viewer.userId());
            requireExpectedMemberType(account, member);
            if (!Objects.equals(project.id(), viewer.projectId())
                || !Objects.equals(member.id(), viewer.memberId())
                || !Objects.equals(member.userId(), viewer.userId())
                || member.authVersion() != viewer.memberAuthVersion()) {
                throw invalidViewerSession();
            }
            if (!hasActionPermission(
                projectRoles.findEffectivePermissions(viewer.projectId(), viewer.memberId()),
                "BIM",
                "VIEW",
                DataScope.PROJECT
            )) {
                throw invalidViewerSession();
            }
            LightweightJobRecord job = requireReadyJob(viewer.projectId(), viewer.jobId());
            if (!viewer.lightweightName().equals(job.lightweightName())) {
                throw invalidViewerSession();
            }
            ViewerRevisionBinding revisionBinding = requireViewerRevisionBinding(job);
            if (!Objects.equals(viewer.revisionId(), revisionBinding.revisionId())
                || !Objects.equals(viewer.revisionChecksum(), revisionBinding.checksum())) {
                throw invalidViewerSession();
            }
        } catch (BusinessException exception) {
            if (isStaleSession(exception)) {
                throw exception;
            }
            throw invalidViewerSession();
        }
        return new AuthorizedViewerAsset(viewer.projectId(), viewer.jobId(), viewer.lightweightName());
    }

    private Long latestReadyJobId(Long projectId) {
        return jobs.findReadyModels(java.util.List.of(projectId)).stream()
            .filter(model -> projectId.equals(model.projectId()))
            .filter(model -> "READY".equalsIgnoreCase(model.status()))
            .filter(model -> Boolean.TRUE.equals(model.viewerAvailable()))
            .filter(model -> hasText(model.lightweightName()))
            .map(LightweightJobRepository.ReadyModelRecord::jobId)
            .findFirst()
            .orElseThrow(() -> new BusinessException(
                "COLLABORATION_READY_MODEL_NOT_FOUND",
                "当前项目暂无可进入 Viewer 的 READY 模型",
                HttpStatus.PRECONDITION_FAILED
            ));
    }

    private LightweightJobRecord requireReadyJob(Long projectId, Long jobId) {
        LightweightJobRecord job = jobs.findById(projectId, jobId)
            .orElseThrow(() -> new BusinessException("COLLABORATION_MODEL_NOT_FOUND", "当前项目模型不存在",
                HttpStatus.NOT_FOUND));
        if (!projectId.equals(job.projectId()) || !jobId.equals(job.id())) {
            throw new BusinessException(
                "COLLABORATION_MODEL_SCOPE_VIOLATION",
                "目标模型不属于当前项目",
                HttpStatus.FORBIDDEN
            );
        }
        if (!"GLANDAR".equalsIgnoreCase(job.engineProvider())
            || !"READY".equalsIgnoreCase(job.status())
            || !Boolean.TRUE.equals(job.viewerAvailable())
            || !hasText(job.lightweightName())
            || !hasText(job.modelAccessAddress())) {
            throw new BusinessException("COLLABORATION_MODEL_NOT_READY", "当前项目模型尚未达到 Viewer 可用状态",
                HttpStatus.CONFLICT);
        }
        return job;
    }

    private ViewerRevisionBinding requireViewerRevisionBinding(LightweightJobRecord job) {
        if (job.sourceRevisionId() == null) {
            return new ViewerRevisionBinding(null, null);
        }
        if (job.sourceObjectVersionId() == null) {
            throw new BusinessException(
                "COLLABORATION_MODEL_NOT_READY",
                "模型版本尚未准备好可用的 Viewer 源文件",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        var source = revisionSources.requireFixed(
            job.projectId(),
            job.fileId(),
            job.sourceRevisionId(),
            job.sourceObjectVersionId()
        );
        return new ViewerRevisionBinding(source.revisionId(), source.checksum());
    }

    private UserAccount requireActiveUser(Long userId) {
        var user = userAccounts.findById(userId)
            .orElseThrow(() -> new BusinessException("COLLABORATION_USER_INACTIVE", "协同用户不存在或已移除",
                HttpStatus.FORBIDDEN));
        if (!"ACTIVE".equalsIgnoreCase(user.status())) {
            throw new BusinessException("COLLABORATION_USER_INACTIVE", "协同用户账号已停用", HttpStatus.FORBIDDEN);
        }
        return user;
    }

    private ValidatedContext requireContextWorkspace(
        Long requestedProjectId,
        String sessionToken
    ) {
        Instant now = clock.instant();
        var boundIdentity = boundIdentityProvider.current();
        WorkspaceSession session;
        Runnable staleSessionRevocation;
        if (boundIdentity.isPresent()) {
            BoundWorkspaceIdentityProvider.Identity identity = boundIdentity.orElseThrow();
            session = workspaceSessions.findActiveBound(
                identity.webSessionId(),
                identity.userId(),
                identity.accountAuthVersion(),
                requestedProjectId,
                now
            ).orElseThrow(this::invalidWorkspace);
            staleSessionRevocation = () -> workspaceSessions.revokeById(session.id(), now);
        } else {
            if (!hasText(sessionToken)) {
                throw invalidWorkspace();
            }
            TokenDigest tokenDigest = new TokenDigest(tokenCodec.sha256(sessionToken));
            session = workspaceSessions.findActive(tokenDigest, now)
                .orElseThrow(this::invalidWorkspace);
            if (!Objects.equals(session.projectId(), requestedProjectId)) {
                workspaceSessions.revoke(tokenDigest, now);
                throw invalidWorkspace();
            }
            staleSessionRevocation = () -> workspaceSessions.revoke(tokenDigest, now);
        }
        var archived = archivedProjectReads.findArchivedMessageWorkspace(
            requestedProjectId,
            session.userId()
        );
        if (archived.isEmpty()) {
            return requireWorkspace(requestedProjectId, sessionToken);
        }
        messagingFeatureGate.requireEnabled();
        WorkspacePrerequisites prerequisites;
        try {
            UserAccount account = requireActiveUser(session.userId());
            prerequisites = archivedWorkspacePrerequisites(
                account,
                requestedProjectId,
                archived.orElseThrow()
            );
            if (!Objects.equals(session.userId(), prerequisites.userId())
                || !Objects.equals(session.projectId(), prerequisites.project().id())
                || !Objects.equals(session.memberId(), prerequisites.member().id())
                || session.memberAuthVersion() != prerequisites.member().authVersion()
                || session.accountAuthVersion() != null
                    && !Objects.equals(
                        session.accountAuthVersion(),
                        prerequisites.accountAuthVersion()
                    )) {
                throw invalidWorkspace();
            }
        } catch (BusinessException exception) {
            staleSessionRevocation.run();
            throw invalidWorkspace();
        }
        Instant effectiveExpiresAt = slideWorkspaceIfNeeded(
            session,
            boundIdentity.map(BoundWorkspaceIdentityProvider.Identity::expiresAt).orElse(null),
            now
        );
        return new ValidatedContext(
            withExpiresAt(session, effectiveExpiresAt),
            prerequisites.project(),
            prerequisites.member(),
            prerequisites.role()
        );
    }

    private ValidatedContext requireWorkspace(Long requestedProjectId, String sessionToken) {
        Instant now = clock.instant();
        var boundIdentity = boundIdentityProvider.current();
        WorkspaceSession session;
        Runnable staleSessionRevocation;
        if (boundIdentity.isPresent()) {
            BoundWorkspaceIdentityProvider.Identity identity = boundIdentity.orElseThrow();
            session = workspaceSessions.findActiveBound(
                identity.webSessionId(),
                identity.userId(),
                identity.accountAuthVersion(),
                requestedProjectId,
                now
            ).orElseThrow(this::invalidWorkspace);
            staleSessionRevocation = () -> workspaceSessions.revokeById(session.id(), now);
        } else {
            if (!hasText(sessionToken)) {
                throw invalidWorkspace();
            }
            TokenDigest tokenDigest = new TokenDigest(tokenCodec.sha256(sessionToken));
            session = workspaceSessions.findActive(tokenDigest, now)
                .orElseThrow(this::invalidWorkspace);
            if (!session.projectId().equals(requestedProjectId)) {
                workspaceSessions.revoke(tokenDigest, now);
                throw invalidWorkspace();
            }
            staleSessionRevocation = () -> workspaceSessions.revoke(tokenDigest, now);
        }
        AccessibleProject project;
        ProjectMembership member;
        ProjectRole role;
        try {
            UserAccount account = requireActiveUser(session.userId());
            if (session.accountAuthVersion() != null
                && !Objects.equals(session.accountAuthVersion(), account.authVersion())) {
                throw ProjectTeamWriteGuard.staleSession();
            }
            requireActiveProjectSpace(session.projectId());
            reconcileLiveInternalMember(account, session.projectId(), session.userId());
            project = projectAccess.requireAccessibleProject(session.userId(), session.projectId());
            member = membershipGuard.requireActive(session.projectId(), session.userId());
            requireExpectedMemberType(account, member);
            if (!Objects.equals(session.memberId(), member.id())
                || session.memberAuthVersion() != member.authVersion()) {
                throw invalidWorkspace();
            }
            role = primaryRole(session.projectId(), member.id());
        } catch (BusinessException exception) {
            staleSessionRevocation.run();
            if (isStaleSession(exception)) {
                throw exception;
            }
            throw invalidWorkspace();
        }
        Instant effectiveExpiresAt = slideWorkspaceIfNeeded(
            session,
            boundIdentity.map(BoundWorkspaceIdentityProvider.Identity::expiresAt).orElse(null),
            now
        );
        return new ValidatedContext(withExpiresAt(session, effectiveExpiresAt), project, member, role);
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
                throw invalidWorkspace();
            }
            return target;
        }
        return session.expiresAt();
    }

    private static WorkspaceSession withExpiresAt(WorkspaceSession session, Instant expiresAt) {
        if (Objects.equals(session.expiresAt(), expiresAt)) {
            return session;
        }
        return new WorkspaceSession(
            session.id(),
            session.webSessionId(),
            session.userId(),
            session.accountAuthVersion(),
            session.audience(),
            session.projectId(),
            session.memberId(),
            session.memberAuthVersion(),
            expiresAt
        );
    }

    private BusinessException invalidLaunch() {
        return new BusinessException("COLLABORATION_LAUNCH_INVALID", "跳转票据无效、已过期或已使用",
            HttpStatus.UNAUTHORIZED);
    }

    private BusinessException invalidWorkspace() {
        return new BusinessException("COLLABORATION_SESSION_INVALID", "协同工作区会话无效或已过期",
            HttpStatus.UNAUTHORIZED);
    }

    private BusinessException invalidViewerSession() {
        return new BusinessException(
            "COLLABORATION_VIEWER_SESSION_INVALID",
            "Viewer 资产会话无效或已过期",
            HttpStatus.UNAUTHORIZED
        );
    }

    private String publicBaseUrl() {
        String baseUrl = properties.getPublicBaseUrl();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        return baseUrl;
    }

    private IssuedLaunch issueLaunch(
        String webSessionId,
        Long userId,
        Long accountAuthVersion,
        Long projectId,
        LaunchRequest request
    ) {
        if (request == null) {
            throw new BusinessException("COLLABORATION_TARGET_INVALID", "不支持的协同跳转目标", HttpStatus.BAD_REQUEST);
        }
        ResolvedLaunchTarget target = resolveLaunchRequest(userId, projectId, request);
        Instant expiresAt = clock.instant().plus(LAUNCH_TTL);
        String launchId = tokenCodec.randomToken();
        launchTickets.insert(new LaunchTicket.New(
            new TokenDigest(tokenCodec.sha256(launchId)),
            webSessionId,
            userId,
            accountAuthVersion,
            projectId,
            target.target(),
            LaunchTicket.COLLAB_AUDIENCE,
            target.targetPath(),
            target.jobId(),
            expiresAt
        ));
        return new IssuedLaunch(launchId, expiresAt, target.targetPath());
    }

    private ResolvedLaunchTarget resolveLaunchRequest(Long userId, Long projectId, LaunchRequest request) {
        String normalized = request.target() == null
            ? ""
            : request.target().trim().toUpperCase(Locale.ROOT);
        if (!"MESSAGES".equals(normalized)) {
            return resolveLaunchTarget(projectId, request.target(), request.jobId());
        }
        String conversationId = request.conversationId() == null
            ? ""
            : request.conversationId().trim();
        if (request.jobId() != null || !CONVERSATION_PUBLIC_ID.matcher(conversationId).matches()) {
            throw new BusinessException(
                "COLLABORATION_TARGET_INVALID",
                "不支持的协同跳转目标",
                HttpStatus.BAD_REQUEST
            );
        }
        requireActiveProjectSpace(projectId);
        teamReconciliation.reconcileMemberCommitted(projectId, userId);
        ProjectMembership member = membershipGuard.requireActive(projectId, userId);
        messagingService.requireVisibleConversationWithContext(
            projectId,
            conversationId,
            new WorkspaceAccessContext(
                null,
                userId,
                projectId,
                member.id(),
                member.memberType(),
                member.authVersion(),
                null
            )
        );
        return new ResolvedLaunchTarget(
            "MESSAGES",
            null,
            "/p/" + projectId + "/messages?conversationId=" + conversationId
        );
    }

    private void requireSessionBoundLaunch(String webSessionId, Long accountAuthVersion) {
        if (!hasText(webSessionId) || accountAuthVersion == null || accountAuthVersion <= 0) {
            throw new BusinessException(
                "CORE_AUTH_SESSION_EXPIRED",
                "登录状态已失效，请重新登录",
                HttpStatus.UNAUTHORIZED
            );
        }
    }

    private BusinessException expiredRootSession() {
        return new BusinessException(
            "CORE_AUTH_SESSION_EXPIRED",
            "登录状态已失效，请重新登录",
            HttpStatus.UNAUTHORIZED
        );
    }

    private boolean ensureActiveProjectSpace(Long projectId, Long userId) {
        var existing = projectSpaces.findByProjectId(projectId);
        boolean initialized = existing.isEmpty();
        if (existing.isEmpty()) {
            projectSpaceInitialization.initialize(projectId, userId);
            existing = projectSpaces.findByProjectId(projectId);
        }
        if (existing.isEmpty()
            || existing.get().status() != com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace.Status.ACTIVE) {
            throw invalidLaunch();
        }
        return initialized;
    }

    private void requireActiveProjectSpace(Long projectId) {
        var existing = projectSpaces.findByProjectId(projectId);
        if (existing.isEmpty()
            || existing.get().status() != com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace.Status.ACTIVE) {
            throw new BusinessException(
                "COLLABORATION_PROJECT_SPACE_INACTIVE",
                "当前项目协同空间已停用",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private ProjectRole primaryRole(Long projectId, Long memberId) {
        return projectRoles.findActiveForMember(projectId, memberId).stream()
            .findFirst()
            .orElseThrow(this::invalidWorkspace);
    }

    private void requireActionPermission(
        ValidatedContext context,
        String moduleCode,
        String actionCode,
        DataScope requiredScope
    ) {
        String requiredModule = moduleCode == null ? "" : moduleCode.trim().toUpperCase(Locale.ROOT);
        String requiredAction = actionCode == null ? "" : actionCode.trim().toUpperCase(Locale.ROOT);
        boolean allowed = !requiredModule.isEmpty()
            && !requiredAction.isEmpty()
            && hasActionPermission(
                projectRoles.findEffectivePermissions(context.project().id(), context.member().id()),
                requiredModule,
                requiredAction,
                requiredScope
            );
        if (!allowed) {
            throw new BusinessException(
                "COLLABORATION_ACTION_DENIED",
                "当前项目角色无权执行此操作",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private boolean hasActionPermission(
        java.util.List<com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission> permissions,
        String moduleCode,
        String actionCode,
        DataScope requiredScope
    ) {
        return permissions.stream().anyMatch(permission -> moduleCode.equals(permission.moduleCode())
            && actionCode.equals(permission.actionCode())
            && (requiredScope == null || permission.dataScope().covers(requiredScope)));
    }

    private WorkspacePrerequisites requireWorkspaceEntry(Long userId, Long projectId) {
        return requireWorkspaceEntry(requireActiveUser(userId), projectId);
    }

    private WorkspacePrerequisites requireWorkspaceEntry(UserAccount account, Long projectId) {
        return requireWorkspaceEntry(account, projectId, true);
    }

    private WorkspacePrerequisites requireWorkspaceEntry(
        UserAccount account,
        Long projectId,
        boolean committedReconciliation
    ) {
        Long userId = account.id();
        boolean initialized = ensureActiveProjectSpace(projectId, userId);
        if (!initialized) {
            reconcileEntryInternalMember(
                account,
                projectId,
                userId,
                committedReconciliation
            );
        }
        AccessibleProject project = projectAccess.requireAccessibleProject(userId, projectId);
        ProjectMembership member = membershipGuard.requireActive(projectId, userId);
        requireExpectedMemberType(account, member);
        ProjectRole role = primaryRole(projectId, member.id());
        return new WorkspacePrerequisites(userId, account.authVersion(), project, member, role);
    }

    private void reconcileEntryInternalMember(
        UserAccount account,
        Long projectId,
        Long userId,
        boolean committedReconciliation
    ) {
        if (account.accountType() == UserAccountType.COMPANY) {
            if (committedReconciliation) {
                teamReconciliation.reconcileMemberCommitted(projectId, userId);
            } else {
                teamReconciliation.reconcileMember(projectId, userId);
            }
        }
    }

    private void reconcileLiveInternalMember(UserAccount account, Long projectId, Long userId) {
        if (account.accountType() != UserAccountType.COMPANY) {
            return;
        }
        if (teamReconciliation.reconcileMemberCommitted(projectId, userId).authorizationChanged()) {
            throw ProjectTeamWriteGuard.staleSession();
        }
    }

    private void requireExpectedMemberType(UserAccount account, ProjectMembership member) {
        ProjectMembership.MemberType expected = account.accountType() == UserAccountType.COLLAB_EXTERNAL
            ? ProjectMembership.MemberType.EXTERNAL
            : ProjectMembership.MemberType.INTERNAL;
        if (member.memberType() != expected) {
            throw invalidWorkspace();
        }
    }

    private boolean isStaleSession(BusinessException exception) {
        return "COLLAB_SESSION_STALE".equals(exception.getCode());
    }

    private WorkspaceSessionResponse issueWorkspaceSession(
        WorkspacePrerequisites prerequisites,
        String targetPath,
        Instant now
    ) {
        Instant expiresAt = now.plus(WORKSPACE_TTL);
        String sessionToken = tokenCodec.randomToken();
        workspaceSessions.insert(new WorkspaceSession.New(
            new TokenDigest(tokenCodec.sha256(sessionToken)),
            prerequisites.userId(),
            prerequisites.project().id(),
            prerequisites.member().id(),
            prerequisites.member().authVersion(),
            expiresAt
        ));
        return new WorkspaceSessionResponse(
            sessionToken,
            prerequisites.project().id(),
            prerequisites.project().name(),
            projectAuthorization.usesSimpleProjectMembership() ? prerequisites.project().roleCode() : prerequisites.role().code(),
            projectAuthorization.usesSimpleProjectMembership()
                ? ("SUPER_ADMIN".equals(prerequisites.project().roleCode()) ? "管理员" : "项目成员") : prerequisites.role().name(),
            targetPath,
            expiresAt
        );
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private Instant earlier(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private record ValidatedContext(
        WorkspaceSession session,
        AccessibleProject project,
        ProjectMembership member,
        ProjectRole role
    ) {
    }

    private record WorkspacePrerequisites(
        Long userId,
        Long accountAuthVersion,
        AccessibleProject project,
        ProjectMembership member,
        ProjectRole role
    ) {
    }

    private record ViewerRevisionBinding(Long revisionId, String checksum) {
    }

    public record AuthorizedViewerAsset(
        Long projectId,
        Long jobId,
        String lightweightName
    ) {
    }

    public record WorkspaceAuthorization(
        Long userId,
        AccessibleProject project,
        Instant expiresAt
    ) {
    }

    public record ProjectDirectoryWorkspaceAuthorization(
        Long userId,
        Long memberId,
        ProjectMembership.MemberType memberType,
        AccessibleProject project,
        Instant expiresAt
    ) {
    }

    public record IssuedLaunch(
        String launchId,
        Instant expiresAt,
        String targetPath
    ) {
    }

    public record ResolvedLaunchTarget(
        String target,
        Long jobId,
        String targetPath
    ) {
    }
}
