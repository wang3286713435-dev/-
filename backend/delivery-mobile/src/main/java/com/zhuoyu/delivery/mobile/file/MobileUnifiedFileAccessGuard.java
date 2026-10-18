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
import com.zhuoyu.delivery.core.rbac.application.PermissionApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileAuthorizationErrorCodes;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import java.util.Optional;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class MobileUnifiedFileAccessGuard {

    private static final String DATAHUB_FILE_READ_PERMISSION = "DATA_STEWARD_FILE_READ";
    private static final String DATAHUB_FILE_PREVIEW_PERMISSION = "DATA_STEWARD_FILE_PREVIEW";
    private static final String DATAHUB_FILE_DOWNLOAD_PERMISSION = "DATA_STEWARD_FILE_DOWNLOAD";

    private final UserAccountRepository userAccounts;
    private final ProjectAccessApplicationService projectAccess;
    private final PermissionApplicationService permissions;
    private final ProjectSpaceRepository projectSpaces;
    private final ProjectTeamReconciliationService teamReconciliation;
    private final ProjectMembershipGuard membershipGuard;
    private final ProjectRoleRepository projectRoles;

    public MobileUnifiedFileAccessGuard(
        UserAccountRepository userAccounts,
        ProjectAccessApplicationService projectAccess,
        PermissionApplicationService permissions,
        ProjectSpaceRepository projectSpaces,
        ProjectTeamReconciliationService teamReconciliation,
        ProjectMembershipGuard membershipGuard,
        ProjectRoleRepository projectRoles
    ) {
        this.userAccounts = userAccounts;
        this.projectAccess = projectAccess;
        this.permissions = permissions;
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
            throw projectAccessRevoked();
        }
        Long userId = current.principal().userId();
        var account = userAccounts.findById(userId)
            .filter(user -> "ACTIVE".equalsIgnoreCase(user.status()))
            .filter(user -> user.accountType() == UserAccountType.COMPANY)
            .orElseThrow(MobileUnifiedFileAccessGuard::accountDisabled);
        try {
            projectAccess.requireAccessibleProject(account.id(), requestedProjectId);
        } catch (BusinessException exception) {
            throw projectAccessRevoked();
        }
        String dataHubPermission = switch (action) {
            case VIEW -> DATAHUB_FILE_READ_PERMISSION;
            case PREVIEW -> DATAHUB_FILE_PREVIEW_PERMISSION;
            case DOWNLOAD -> DATAHUB_FILE_DOWNLOAD_PERMISSION;
            case SHARE -> DATAHUB_FILE_DOWNLOAD_PERMISSION;
            default -> null;
        };
        if (dataHubPermission != null) {
            boolean allowed = Optional.ofNullable(
                    permissions.listPermissionCodes(account.id(), requestedProjectId)
                )
                .orElseGet(List::of)
                .contains(dataHubPermission);
            if (!allowed) {
                throw fileActionForbidden();
            }
            return new AccessContext(account.id(), requestedProjectId, null, 0L);
        }
        ProjectSpace space = projectSpaces.findByProjectId(requestedProjectId)
            .filter(candidate -> candidate.status() == ProjectSpace.Status.ACTIVE)
            .orElseThrow(MobileUnifiedFileAccessGuard::projectInactive);
        if (!Objects.equals(space.projectId(), requestedProjectId)) {
            throw projectAccessRevoked();
        }
        teamReconciliation.reconcileMemberCommitted(requestedProjectId, account.id());
        ProjectMembership member;
        try {
            member = membershipGuard.requireActive(requestedProjectId, account.id());
        } catch (BusinessException exception) {
            throw projectAccessRevoked();
        }
        if (!Objects.equals(member.projectId(), requestedProjectId)
            || !Objects.equals(member.userId(), account.id())
            || member.memberType() != ProjectMembership.MemberType.INTERNAL) {
            throw projectAccessRevoked();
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
            if (action == FileAction.UPLOAD || action == FileAction.UPLOAD_VERSION) {
                throw new BusinessException(
                    MobileAuthorizationErrorCodes.UPLOAD_PERMISSION_REVOKED,
                    "当前项目上传权限已撤销",
                    HttpStatus.FORBIDDEN
                );
            }
            throw fileActionForbidden();
        }
        return new AccessContext(
            account.id(),
            requestedProjectId,
            member.id(),
            member.authVersion()
        );
    }

    private static String actionCode(FileAction action) {
        if (action == null) {
            throw invalidContext();
        }
        return action.name();
    }

    private static BusinessException invalidContext() {
        return new BusinessException(
            "FILE_ACCESS_CONTEXT_INVALID",
            "移动会话与当前项目不一致，请重新进入项目",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException accountDisabled() {
        return new BusinessException(
            MobileAuthorizationErrorCodes.ACCOUNT_DISABLED,
            "当前员工账号不可用",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException projectAccessRevoked() {
        return new BusinessException(
            MobileAuthorizationErrorCodes.PROJECT_ACCESS_REVOKED,
            "当前项目授权已撤销，请重新选择项目",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException projectInactive() {
        return new BusinessException(
            MobileAuthorizationErrorCodes.PROJECT_INACTIVE,
            "当前项目已停用",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException fileActionForbidden() {
        return new BusinessException(
            "FILE_ACTION_FORBIDDEN",
            "当前项目角色无权执行此文件操作",
            HttpStatus.FORBIDDEN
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
