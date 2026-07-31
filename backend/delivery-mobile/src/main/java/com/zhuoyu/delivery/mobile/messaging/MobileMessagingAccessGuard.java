package com.zhuoyu.delivery.mobile.messaging;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.ProjectSummary;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class MobileMessagingAccessGuard {

    private static final String CHAT_VIEW = "CHAT:VIEW:PROJECT";
    private static final String CHAT_SEND = "CHAT:SEND:PROJECT";
    private static final String PROJECT_SCOPE = "PROJECT";

    private final UserAccountRepository userAccounts;
    private final ProjectAccessApplicationService projectAccess;
    private final ProjectAuthorizationApplicationService authorization;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectTeamReconciliationService teamReconciliation;
    private final ProjectMembershipGuard membershipGuard;

    public MobileMessagingAccessGuard(
        UserAccountRepository userAccounts,
        ProjectAccessApplicationService projectAccess,
        ProjectAuthorizationApplicationService authorization,
        ProjectSpaceRepository projectSpaces,
        ProjectTeamReconciliationService teamReconciliation,
        ProjectMembershipGuard membershipGuard
    ) {
        this.userAccounts = userAccounts;
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.projectSpaces = projectSpaces;
        this.teamReconciliation = teamReconciliation;
        this.membershipGuard = membershipGuard;
    }

    public ProjectAccess require(
        CurrentMobileSession current,
        Long requestedProjectId,
        Action action
    ) {
        if (current == null
            || current.principal() == null
            || requestedProjectId == null
            || !Objects.equals(current.principal().currentProjectId(), requestedProjectId)) {
            throw projectAccessRevoked();
        }
        UserAccount account = requireAccount(current);
        AccessibleProject project;
        try {
            project = projectAccess.requireAccessibleProject(account.id(), requestedProjectId);
        } catch (BusinessException exception) {
            throw projectAccessRevoked();
        }
        return requireProject(account, project, action);
    }

    public List<ProjectAccess> listReadableProjects(CurrentMobileSession current) {
        UserAccount account = requireAccount(current);
        List<AccessibleProject> accessible = Optional.ofNullable(
            projectAccess.listAccessibleProjects(account.id())
        ).orElseGet(List::of);
        List<Long> projectIds = accessible.stream()
            .map(AccessibleProject::id)
            .filter(Objects::nonNull)
            .toList();
        Set<Long> allowed = authorization.listAllowedProjectIds(
            account.id(),
            projectIds,
            CHAT_VIEW,
            PROJECT_SCOPE
        );
        List<ProjectAccess> result = new ArrayList<>();
        for (AccessibleProject project : accessible) {
            if (project.id() == null || !allowed.contains(project.id())) {
                continue;
            }
            try {
                result.add(requireProject(account, project, Action.VIEW));
            } catch (BusinessException | IllegalStateException ignored) {
                // Cross-project aggregation omits resources that fail current authoritative checks.
            }
        }
        return List.copyOf(result);
    }

    private ProjectAccess requireProject(
        UserAccount account,
        AccessibleProject project,
        Action action
    ) {
        String permission = action == Action.SEND ? CHAT_SEND : CHAT_VIEW;
        try {
            authorization.requireAllowed(
                account.id(),
                project.id(),
                permission,
                PROJECT_SCOPE
            );
        } catch (BusinessException exception) {
            throw action == Action.SEND ? sendForbidden() : viewForbidden();
        }
        ProjectSpace space = projectSpaces.findByProjectId(project.id())
            .filter(candidate -> candidate.status() == ProjectSpace.Status.ACTIVE)
            .orElseThrow(MobileMessagingAccessGuard::projectInactive);
        if (!Objects.equals(space.projectId(), project.id())) {
            throw projectAccessRevoked();
        }
        try {
            teamReconciliation.reconcileMemberCommitted(project.id(), account.id());
        } catch (BusinessException exception) {
            throw projectAccessRevoked();
        }
        ProjectMembership member;
        try {
            member = membershipGuard.requireActive(project.id(), account.id());
        } catch (BusinessException exception) {
            throw projectAccessRevoked();
        }
        if (!Objects.equals(member.projectId(), project.id())
            || !Objects.equals(member.userId(), account.id())
            || member.memberType() != ProjectMembership.MemberType.INTERNAL
            || !member.isActive()) {
            throw projectAccessRevoked();
        }
        return new ProjectAccess(
            new ProjectSummary(
                Long.toString(project.id()),
                project.code(),
                project.name()
            ),
            new WorkspaceAccessContext(
                null,
                account.id(),
                project.id(),
                member.id(),
                member.memberType(),
                member.authVersion(),
                null
            )
        );
    }

    private UserAccount requireAccount(CurrentMobileSession current) {
        if (current == null || current.principal() == null) {
            throw sessionExpired();
        }
        UserAccount account = userAccounts.findById(current.principal().userId())
            .filter(candidate -> "ACTIVE".equalsIgnoreCase(candidate.status()))
            .filter(candidate -> candidate.accountType() == UserAccountType.COMPANY)
            .orElseThrow(MobileMessagingAccessGuard::accountDisabled);
        if (!Objects.equals(account.authVersion(), current.principal().authVersion())) {
            throw sessionExpired();
        }
        return account;
    }

    private static BusinessException sessionExpired() {
        return error(
            "MOBILE_MESSAGING_SESSION_EXPIRED",
            "移动会话已失效，请重新登录",
            HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException accountDisabled() {
        return error(
            "MOBILE_MESSAGING_ACCOUNT_DISABLED",
            "当前员工账号不可用",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException projectAccessRevoked() {
        return error(
            "MOBILE_MESSAGING_PROJECT_ACCESS_REVOKED",
            "当前项目授权已撤销，请重新选择项目",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException projectInactive() {
        return error(
            "MOBILE_MESSAGING_PROJECT_INACTIVE",
            "当前项目协同空间不可用",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException viewForbidden() {
        return error(
            "MOBILE_MESSAGING_VIEW_FORBIDDEN",
            "当前项目角色无权查看消息",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException sendForbidden() {
        return error(
            "MOBILE_MESSAGING_SEND_FORBIDDEN",
            "当前项目角色无权发送消息",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException error(String code, String message, HttpStatus status) {
        return new BusinessException(code, message, status);
    }

    public enum Action {
        VIEW,
        SEND
    }

    public record ProjectAccess(
        ProjectSummary project,
        WorkspaceAccessContext context
    ) {
    }
}
