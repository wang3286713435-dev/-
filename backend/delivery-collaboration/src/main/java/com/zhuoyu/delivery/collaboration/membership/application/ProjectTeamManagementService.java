package com.zhuoyu.delivery.collaboration.membership.application;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectTeamManagementService {

    private final ProjectMembershipRepository membershipRepository;
    private final ProjectRoleRepository roleRepository;
    private final ProjectAuditService audit;

    public ProjectTeamManagementService(
        ProjectMembershipRepository membershipRepository,
        ProjectRoleRepository roleRepository,
        ProjectAuditService audit
    ) {
        this.membershipRepository = membershipRepository;
        this.roleRepository = roleRepository;
        this.audit = audit;
    }

    @Transactional
    public void replaceMemberRoles(
        Long actorUserId,
        Long projectId,
        Long targetMemberId,
        List<Long> roleIds
    ) {
        ProjectMembership actor = requireManager(actorUserId, projectId);
        ProjectMembership target = membershipRepository.findByProjectAndId(projectId, targetMemberId)
            .filter(ProjectMembership::isActive)
            .orElseThrow(ProjectTeamManagementService::memberNotFound);
        List<Long> normalizedRoleIds = normalizeRoleIds(roleIds);
        List<ProjectRole> roles = roleRepository.findActiveByIds(projectId, normalizedRoleIds);
        if (roles.size() != normalizedRoleIds.size()) {
            throw roleNotFound();
        }
        boolean retainsProjectOwner = roles.stream()
            .anyMatch(role -> SystemRoleCode.PROJECT_OWNER.code().equals(role.code()));
        if (!retainsProjectOwner
            && membershipRepository.isLastActiveProjectOwnerForUpdate(projectId, targetMemberId)) {
            throw lastProjectOwnerRequired();
        }
        if (target.memberType() == ProjectMembership.MemberType.EXTERNAL
            && retainsProjectOwner) {
            throw new BusinessException(
                "COLLAB_EXTERNAL_OWNER_FORBIDDEN",
                "外部成员不能成为项目负责人",
                HttpStatus.FORBIDDEN
            );
        }
        List<ProjectPermission> actorPermissions = roleRepository.findEffectivePermissions(projectId, actor.id());
        List<ProjectPermission> requestedPermissions = roleRepository.findPermissionsForRoles(projectId, normalizedRoleIds);
        if (target.memberType() == ProjectMembership.MemberType.EXTERNAL
            && requestedPermissions.stream().anyMatch(permission ->
                "TEAM".equals(permission.moduleCode()) && "MANAGE".equals(permission.actionCode())
            )) {
            throw new BusinessException(
                "COLLAB_EXTERNAL_MANAGER_PERMISSION_FORBIDDEN",
                "外部成员不能获得项目团队管理权限",
                HttpStatus.FORBIDDEN
            );
        }
        if (target.memberType() == ProjectMembership.MemberType.EXTERNAL
            && requestedPermissions.stream().anyMatch(permission ->
                permission.dataScope() != DataScope.SELF && permission.dataScope() != DataScope.SHARED
            )) {
            throw new BusinessException(
                "COLLAB_EXTERNAL_DATA_SCOPE_FORBIDDEN",
                "外部成员只能获得本人或明确共享范围的数据权限",
                HttpStatus.FORBIDDEN
            );
        }
        requireWithinAuthorizationCeiling(actorPermissions, requestedPermissions);
        roleRepository.replaceAssignments(projectId, targetMemberId, normalizedRoleIds, actorUserId);
        if (!membershipRepository.incrementAuthVersion(projectId, targetMemberId)) {
            throw memberNotFound();
        }
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.MEMBER_ROLES_REPLACE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            targetMemberId
        );
    }

    @Transactional
    public ProjectRole createCustomRole(
        Long actorUserId,
        Long projectId,
        String code,
        String name,
        String description,
        List<ProjectPermission> permissions
    ) {
        ProjectMembership actor = requireManager(actorUserId, projectId);
        List<ProjectPermission> requestedPermissions = normalizePermissions(permissions);
        requireWithinAuthorizationCeiling(
            roleRepository.findEffectivePermissions(projectId, actor.id()),
            requestedPermissions
        );
        ProjectRole created = roleRepository.createCustomRole(
            projectId,
            normalizeCustomRoleCode(code),
            normalizeRoleName(name),
            normalizeDescription(description),
            requestedPermissions,
            actorUserId
        );
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.CUSTOM_ROLE_CREATE,
            ProjectAuditService.Target.PROJECT_ROLE,
            created.id()
        );
        return created;
    }

    @Transactional
    public void disableMember(Long actorUserId, Long projectId, Long targetMemberId) {
        requireManager(actorUserId, projectId);
        membershipRepository.findByProjectAndId(projectId, targetMemberId)
            .filter(ProjectMembership::isActive)
            .orElseThrow(ProjectTeamManagementService::memberNotFound);
        if (membershipRepository.isLastActiveProjectOwnerForUpdate(projectId, targetMemberId)) {
            throw lastProjectOwnerRequired();
        }
        if (!membershipRepository.disable(projectId, targetMemberId)) {
            throw memberNotFound();
        }
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.MEMBER_DISABLE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            targetMemberId
        );
    }

    private static List<Long> normalizeRoleIds(List<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty() || roleIds.stream().anyMatch(java.util.Objects::isNull)) {
            throw roleNotFound();
        }
        return List.copyOf(new LinkedHashSet<>(roleIds));
    }

    private ProjectMembership requireManager(Long actorUserId, Long projectId) {
        ProjectMembership actor = membershipRepository.findActiveByProjectAndUser(projectId, actorUserId)
            .orElseThrow(ProjectTeamManagementService::managerRequired);
        if (!roleRepository.memberHasRole(projectId, actor.id(), SystemRoleCode.PROJECT_OWNER.code())) {
            throw managerRequired();
        }
        return actor;
    }

    private static void requireWithinAuthorizationCeiling(
        List<ProjectPermission> actorPermissions,
        List<ProjectPermission> requestedPermissions
    ) {
        if (requestedPermissions.stream().anyMatch(requested -> actorPermissions.stream().noneMatch(
            granted -> granted.covers(requested)
        ))) {
            throw new BusinessException(
                "COLLAB_PERMISSION_ESCALATION_FORBIDDEN",
                "不能授予超过操作者权限上限的角色",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private static List<ProjectPermission> normalizePermissions(List<ProjectPermission> permissions) {
        if (permissions == null || permissions.isEmpty() || permissions.stream().anyMatch(java.util.Objects::isNull)) {
            throw new BusinessException(
                "COLLAB_ROLE_PERMISSION_REQUIRED",
                "自定义角色至少需要一项权限",
                HttpStatus.BAD_REQUEST
            );
        }
        Set<String> actionKeys = permissions.stream()
            .map(permission -> permission.moduleCode() + "/" + permission.actionCode())
            .collect(Collectors.toSet());
        if (actionKeys.size() != permissions.size()) {
            throw new BusinessException(
                "COLLAB_ROLE_PERMISSION_DUPLICATED",
                "同一模块和动作只能配置一个数据范围",
                HttpStatus.BAD_REQUEST
            );
        }
        return List.copyOf(permissions);
    }

    private static String normalizeCustomRoleCode(String code) {
        String normalized = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        boolean reserved = java.util.Arrays.stream(SystemRoleCode.values())
            .anyMatch(systemRole -> systemRole.code().equals(normalized));
        if (reserved || !normalized.matches("[A-Z][A-Z0-9_]{2,63}")) {
            throw new BusinessException(
                "COLLAB_CUSTOM_ROLE_CODE_INVALID",
                "自定义角色编码不合法或与系统角色重复",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private static String normalizeRoleName(String name) {
        String normalized = name == null ? "" : name.trim();
        if (normalized.isEmpty() || normalized.length() > 128) {
            throw new BusinessException(
                "COLLAB_CUSTOM_ROLE_NAME_INVALID",
                "自定义角色名称不合法",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private static String normalizeDescription(String description) {
        if (description == null || description.isBlank()) {
            return null;
        }
        String normalized = description.trim();
        if (normalized.length() > 512) {
            throw new BusinessException(
                "COLLAB_CUSTOM_ROLE_DESCRIPTION_INVALID",
                "自定义角色说明过长",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private static BusinessException managerRequired() {
        return new BusinessException(
            "COLLAB_PROJECT_MANAGER_REQUIRED",
            "只有当前项目负责人可以管理项目团队",
            HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException memberNotFound() {
        return new BusinessException(
            "COLLAB_MEMBER_NOT_FOUND",
            "当前项目成员不存在或已失效",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException roleNotFound() {
        return new BusinessException(
            "COLLAB_ROLE_NOT_FOUND",
            "当前项目角色不存在或已失效",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException lastProjectOwnerRequired() {
        return new BusinessException(
            "COLLAB_LAST_PROJECT_OWNER_REQUIRED",
            "项目至少需要保留一名有效的项目负责人",
            HttpStatus.CONFLICT
        );
    }
}
