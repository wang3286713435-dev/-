package com.zhuoyu.delivery.collaboration.application;

import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.BoundWorkspaceResponse;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.WorkspaceSession;
import com.zhuoyu.delivery.collaboration.session.repository.ArchivedProjectReadRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CollaborationBoundWorkspaceTransactionService {

    private static final Duration WORKSPACE_TTL = Duration.ofMinutes(30);

    private final WebSessionStore webSessions;
    private final UserAccountRepository userAccounts;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectAccessApplicationService projectAccess;
    private final ProjectMembershipRepository projectMemberships;
    private final ProjectRoleRepository projectRoles;
    private final JdbcWorkspaceSessionRepository workspaceSessions;
    private final ArchivedProjectReadRepository archivedProjectReads;
    private final CollaborationMessagingFeatureGate messagingFeatureGate;
    private final CollaborationTokenCodec tokenCodec;
    private final Clock clock;

    public CollaborationBoundWorkspaceTransactionService(
        WebSessionStore webSessions,
        UserAccountRepository userAccounts,
        ProjectSpaceRepository projectSpaces,
        ProjectAccessApplicationService projectAccess,
        ProjectMembershipRepository projectMemberships,
        ProjectRoleRepository projectRoles,
        JdbcWorkspaceSessionRepository workspaceSessions,
        ArchivedProjectReadRepository archivedProjectReads,
        CollaborationMessagingFeatureGate messagingFeatureGate,
        CollaborationTokenCodec tokenCodec,
        Clock clock
    ) {
        this.webSessions = webSessions;
        this.userAccounts = userAccounts;
        this.projectSpaces = projectSpaces;
        this.projectAccess = projectAccess;
        this.projectMemberships = projectMemberships;
        this.projectRoles = projectRoles;
        this.workspaceSessions = workspaceSessions;
        this.archivedProjectReads = archivedProjectReads;
        this.messagingFeatureGate = messagingFeatureGate;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BoundWorkspaceResponse enterPrepared(EntryCommand command) {
        return enterInCurrentTransaction(command);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public BoundWorkspaceResponse enterAtomically(EntryCommand command) {
        return enterInCurrentTransaction(command);
    }

    private BoundWorkspaceResponse enterInCurrentTransaction(EntryCommand command) {
        Instant now = clock.instant();
        CollaborationWebAuthDtos.LobbyUser lobbyUser = command == null
            ? null
            : command.lobbyUser();
        if (!valid(lobbyUser, command, now)) {
            throw invalidWorkspace();
        }
        try {
            if (!webSessions.claimIfActive(
                lobbyUser.webSessionId(),
                lobbyUser.userId(),
                lobbyUser.accountAuthVersion(),
                now
            )) {
                throw invalidWorkspace();
            }
            UserAccount account = requireActiveCompanyAccount(lobbyUser);
            FinalEntry entry;
            String resolvedTargetPath = command.targetPath();
            try {
                entry = requireActiveEntry(account, command.projectId());
            } catch (BusinessException activeEntryFailure) {
                if (!command.allowArchivedMessagesFallback()) {
                    throw activeEntryFailure;
                }
                messagingFeatureGate.requireEnabled();
                entry = requireArchivedEntry(account, command.projectId());
                resolvedTargetPath = messagesPath(command.projectId());
            }
            Instant expiresAt = earlier(now.plus(WORKSPACE_TTL), lobbyUser.expiresAt());
            workspaceSessions.upsertBound(new WorkspaceSession.New(
                new TokenDigest(tokenCodec.sha256(tokenCodec.randomToken())),
                lobbyUser.webSessionId(),
                account.id(),
                account.authVersion(),
                "COLLAB",
                entry.project().id(),
                entry.member().id(),
                entry.member().authVersion(),
                expiresAt
            ));
            return new BoundWorkspaceResponse(
                entry.project().id(),
                entry.project().name(),
                entry.role().code(),
                entry.role().name(),
                resolvedTargetPath,
                expiresAt
            );
        } catch (BusinessException exception) {
            if ("FEATURE_DISABLED".equals(exception.getCode())) {
                throw exception;
            }
            throw invalidWorkspace();
        }
    }

    private UserAccount requireActiveCompanyAccount(
        CollaborationWebAuthDtos.LobbyUser lobbyUser
    ) {
        UserAccount account = userAccounts.findById(lobbyUser.userId())
            .orElseThrow(CollaborationBoundWorkspaceTransactionService::invalidWorkspace);
        if (!"ACTIVE".equalsIgnoreCase(account.status())
            || account.accountType() != UserAccountType.COMPANY
            || !Objects.equals(account.authVersion(), lobbyUser.accountAuthVersion())) {
            throw invalidWorkspace();
        }
        return account;
    }

    private FinalEntry requireActiveEntry(UserAccount account, Long projectId) {
        ProjectSpace projectSpace = projectSpaces.findByProjectId(projectId)
            .filter(space -> space.status() == ProjectSpace.Status.ACTIVE)
            .orElseThrow(CollaborationBoundWorkspaceTransactionService::invalidWorkspace);
        if (!Objects.equals(projectSpace.projectId(), projectId)) {
            throw invalidWorkspace();
        }
        AccessibleProject project = projectAccess.requireAccessibleProject(account.id(), projectId);
        ProjectMembership member = projectMemberships
            .findInternalByProjectAndUserForUpdate(projectId, account.id())
            .filter(ProjectMembership::isActive)
            .orElseThrow(CollaborationBoundWorkspaceTransactionService::invalidWorkspace);
        if (!Objects.equals(project.id(), projectId)
            || !Objects.equals(member.projectId(), projectId)
            || !Objects.equals(member.userId(), account.id())
            || member.memberType() != ProjectMembership.MemberType.INTERNAL) {
            throw invalidWorkspace();
        }
        ProjectRole role = projectRoles.findActiveForMemberForUpdate(projectId, member.id()).stream()
            .filter(candidate -> Objects.equals(candidate.projectId(), projectId))
            .filter(candidate -> candidate.status() == ProjectRole.Status.ACTIVE)
            .findFirst()
            .orElseThrow(CollaborationBoundWorkspaceTransactionService::invalidWorkspace);
        return new FinalEntry(project, member, role);
    }

    private FinalEntry requireArchivedEntry(UserAccount account, Long projectId) {
        var archived = archivedProjectReads.findArchivedMessageWorkspace(projectId, account.id())
            .orElseThrow(CollaborationBoundWorkspaceTransactionService::invalidWorkspace);
        if (!Objects.equals(archived.projectId(), projectId)
            || archived.memberId() == null
            || archived.memberAuthVersion() <= 0
            || archived.roleId() == null
            || !hasText(archived.projectCode())
            || !hasText(archived.projectName())
            || !hasText(archived.roleCode())
            || !hasText(archived.roleName())) {
            throw invalidWorkspace();
        }
        ProjectRole.Type roleType;
        try {
            roleType = ProjectRole.Type.valueOf(archived.roleType());
        } catch (RuntimeException invalidRoleType) {
            throw invalidWorkspace();
        }
        return new FinalEntry(
            new AccessibleProject(
                projectId,
                archived.projectCode(),
                archived.projectName(),
                null,
                "ARCHIVED",
                null,
                archived.roleCode(),
                archived.roleName()
            ),
            new ProjectMembership(
                archived.memberId(),
                projectId,
                account.id(),
                null,
                ProjectMembership.MemberType.INTERNAL,
                ProjectMembership.Status.ACTIVE,
                archived.memberAuthVersion(),
                null,
                null
            ),
            new ProjectRole(
                archived.roleId(),
                projectId,
                archived.roleCode(),
                archived.roleName(),
                archived.roleDescription(),
                roleType,
                ProjectRole.Status.ACTIVE
            )
        );
    }

    private static boolean valid(
        CollaborationWebAuthDtos.LobbyUser lobbyUser,
        EntryCommand command,
        Instant now
    ) {
        return lobbyUser != null
            && command.projectId() != null
            && lobbyUser.userId() != null
            && lobbyUser.accountType() == UserAccountType.COMPANY
            && hasText(lobbyUser.webSessionId())
            && lobbyUser.accountAuthVersion() != null
            && lobbyUser.expiresAt() != null
            && lobbyUser.expiresAt().isAfter(now)
            && validTargetPath(command.projectId(), command.targetPath());
    }

    private static boolean validTargetPath(Long projectId, String targetPath) {
        if (projectId == null || !hasText(targetPath)) {
            return false;
        }
        String projectPrefix = "/p/" + projectId + "/";
        return targetPath.startsWith(projectPrefix)
            && !targetPath.contains("\\")
            && !targetPath.contains("//")
            && !targetPath.contains("..")
            && !targetPath.contains("#")
            && !targetPath.contains("\r")
            && !targetPath.contains("\n");
    }

    private static String messagesPath(Long projectId) {
        return "/p/" + projectId + "/messages";
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static Instant earlier(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private static BusinessException invalidWorkspace() {
        return new BusinessException(
            "COLLABORATION_SESSION_INVALID",
            "协同工作区会话无效或已过期",
            HttpStatus.UNAUTHORIZED
        );
    }

    public record EntryCommand(
        CollaborationWebAuthDtos.LobbyUser lobbyUser,
        Long projectId,
        String targetPath,
        boolean allowArchivedMessagesFallback
    ) {
    }

    private record FinalEntry(
        AccessibleProject project,
        ProjectMembership member,
        ProjectRole role
    ) {
    }
}
