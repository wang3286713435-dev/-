package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import java.util.Optional;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class MobileUnifiedFileAccessGuard {

    private final UserAccountRepository userAccounts;
    private final ProjectAccessApplicationService projectAccess;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectTeamReconciliationService teamReconciliation;
    private final ProjectMembershipGuard membershipGuard;
    private final ProjectRoleRepository projectRoles;

    public MobileUnifiedFileAccessGuard(
        UserAccountRepository userAccounts,
        ProjectAccessApplicationService projectAccess,
        ProjectSpaceRepository projectSpaces,
        ProjectTeamReconciliationService teamReconciliation,
        ProjectMembershipGuard membershipGuard,
        ProjectRoleRepository projectRoles
    ) {
        this.userAccounts = userAccounts;
        this.projectAccess = projectAccess;
        this.projectSpaces = projectSpaces;
        this.teamReconciliation = teamReconciliation;
        this.membershipGuard = membershipGuard;
        this.projectRoles = projectRoles;
    }

    public AccessContext require(
        CurrentMobileSession current,
        Long requestedProjectId,
        FileAction action
    ) {
        if (current == null
            || current.principal() == null
            || requestedProjectId == null
            || !Objects.equals(current.principal().currentProjectId(), requestedProjectId)) {
            throw invalidContext();
        }
        Long userId = current.principal().userId();
        var account = userAccounts.findById(userId)
            .filter(user -> "ACTIVE".equalsIgnoreCase(user.status()))
            .filter(user -> user.accountType() == UserAccountType.COMPANY)
            .orElseThrow(MobileUnifiedFileAccessGuard::invalidContext);
        projectAccess.requireAccessibleProject(account.id(), requestedProjectId);
        ProjectSpace space = projectSpaces.findByProjectId(requestedProjectId)
            .filter(candidate -> candidate.status() == ProjectSpace.Status.ACTIVE)
            .orElseThrow(MobileUnifiedFileAccessGuard::resourceNotFound);
        if (!Objects.equals(space.projectId(), requestedProjectId)) {
            throw resourceNotFound();
        }
        teamReconciliation.reconcileMemberCommitted(requestedProjectId, account.id());
        ProjectMembership member = membershipGuard.requireActive(requestedProjectId, account.id());
        if (!Objects.equals(member.projectId(), requestedProjectId)
            || !Objects.equals(member.userId(), account.id())
            || member.memberType() != ProjectMembership.MemberType.INTERNAL) {
            throw resourceNotFound();
        }
        ProjectPermission required = new ProjectPermission(
            "FILE",
            actionCode(action),
            DataScope.PROJECT
        );
        boolean allowed = Optional.ofNullable(
                projectRoles.findEffectivePermissions(requestedProjectId, member.id())
            )
            .orElseGet(List::of)
            .stream()
            .anyMatch(permission -> permission.covers(required));
        if (!allowed) {
            throw new BusinessException(
                "FILE_ACTION_FORBIDDEN",
                "当前项目角色无权执行此文件操作",
                HttpStatus.FORBIDDEN
            );
        }
        return new AccessContext(
            account.id(),
            requestedProjectId,
            member.id(),
            member.authVersion()
        );
    }

    private static String actionCode(FileAction action) {
        if (action == FileAction.VIEW
            || action == FileAction.PREVIEW
            || action == FileAction.DOWNLOAD) {
            return action.name();
        }
        throw invalidContext();
    }

    private static BusinessException invalidContext() {
        return new BusinessException(
            "FILE_ACCESS_CONTEXT_INVALID",
            "移动会话与当前项目不一致，请重新进入项目",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "FILE_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    public record AccessContext(
        Long userId,
        Long projectId,
        Long memberId,
        long memberAuthVersion
    ) {
    }
}
