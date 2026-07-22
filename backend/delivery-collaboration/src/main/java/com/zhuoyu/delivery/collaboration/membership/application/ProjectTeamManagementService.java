package com.zhuoyu.delivery.collaboration.membership.application;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectUnit;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectUnitRepository;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.session.application.ProjectSessionInvalidationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectTeamManagementService {

    private static final String USER_TEAM_MANAGEMENT = "USER_TEAM_MANAGEMENT";
    private static final Set<String> PROJECT_OWNER_PROTECTED_PERMISSIONS = Set.of(
        "BUSINESS:VIEW",
        "BUSINESS:EDIT",
        "BIM:MOVE_NODE",
        "BIM:ARCHIVE",
        "BIM:RESTORE"
    );

    private final ProjectTeamWriteGuard writeGuard;
    private final ProjectMembershipRepository membershipRepository;
    private final ProjectRoleRepository roleRepository;
    private final ProjectUnitRepository unitRepository;
    private final CoreProjectMembershipSource coreMemberships;
    private final ProjectSessionInvalidationService sessionInvalidation;
    private final ProjectAuditService audit;

    public ProjectTeamManagementService(
        ProjectTeamWriteGuard writeGuard,
        ProjectMembershipRepository membershipRepository,
        ProjectRoleRepository roleRepository,
        ProjectUnitRepository unitRepository,
        CoreProjectMembershipSource coreMemberships,
        ProjectSessionInvalidationService sessionInvalidation,
        ProjectAuditService audit
    ) {
        this.writeGuard = writeGuard;
        this.membershipRepository = membershipRepository;
        this.roleRepository = roleRepository;
        this.unitRepository = unitRepository;
        this.coreMemberships = coreMemberships;
        this.sessionInvalidation = sessionInvalidation;
        this.audit = audit;
    }

    @Transactional
    public ProjectMembership updateMemberUnit(
        Long actorUserId,
        Long projectId,
        Long targetMemberId,
        Long unitId
    ) {
        writeGuard.requireManager(actorUserId, projectId);
        ProjectMembership target = membershipRepository.findByProjectAndIdForUpdate(projectId, targetMemberId)
            .filter(ProjectMembership::isActive)
            .orElseThrow(ProjectTeamManagementService::memberNotFound);
        if (unitId != null) {
            unitRepository.findByProjectAndIdForUpdate(projectId, unitId)
                .filter(unit -> unit.status() == ProjectUnit.Status.ACTIVE)
                .orElseThrow(ProjectTeamManagementService::unitNotFound);
        }
        if (java.util.Objects.equals(target.unitId(), unitId)) {
            return target;
        }
        if (!membershipRepository.updateUnitAndIncrementAuthVersion(projectId, targetMemberId, unitId)) {
            throw memberNotFound();
        }
        sessionInvalidation.invalidateMember(projectId, targetMemberId);
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.MEMBER_UNIT_UPDATE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            targetMemberId,
            new ProjectAuditService.ChangeDetails(
                state("unitId", target.unitId()),
                state("unitId", unitId),
                null,
                USER_TEAM_MANAGEMENT
            )
        );
        return membershipRepository.findByProjectAndId(projectId, targetMemberId)
            .orElseThrow(ProjectTeamManagementService::memberNotFound);
    }

    @Transactional
    public MemberRolesUpdate replaceMemberRoles(
        Long actorUserId,
        Long projectId,
        Long targetMemberId,
        List<Long> roleIds,
        String changeReason
    ) {
        ProjectMembership actor = writeGuard.requireManager(actorUserId, projectId);
        ProjectMembership target = membershipRepository.findByProjectAndIdForUpdate(projectId, targetMemberId)
            .filter(ProjectMembership::isActive)
            .orElseThrow(ProjectTeamManagementService::memberNotFound);
        String reason = requireChangeReason(changeReason);
        List<ProjectRole> currentRoles = roleRepository.findActiveForMemberForUpdate(projectId, targetMemberId);
        List<Long> normalizedRoleIds = normalizeConfigurableRoleIds(roleIds);
        List<ProjectRole> requestedRoles = lockRequestedRoles(projectId, normalizedRoleIds);
        if (requestedRoles.stream().anyMatch(role ->
            SystemRoleCode.PROJECT_OWNER.code().equals(role.code())
        )) {
            throw new BusinessException(
                "COLLAB_PROJECT_OWNER_MANAGED_BY_PROJECT_PLATFORM",
                "项目负责人角色只能由项目管理平台管理",
                HttpStatus.CONFLICT
            );
        }
        List<ProjectPermission> actorPermissions = roleRepository.findEffectivePermissions(projectId, actor.id());
        List<ProjectPermission> requestedPermissions = roleRepository.findPermissionsForRoles(projectId, normalizedRoleIds);
        List<Long> requestedCustomRoleIds = requestedRoles.stream()
            .filter(role -> role.type() == ProjectRole.Type.CUSTOM)
            .map(ProjectRole::id)
            .toList();
        List<ProjectPermission> requestedCustomPermissions = requestedCustomRoleIds.isEmpty()
            ? List.of()
            : requestedCustomRoleIds.size() == requestedRoles.size()
                ? requestedPermissions
                : roleRepository.findPermissionsForRoles(projectId, requestedCustomRoleIds);
        rejectProjectOwnerProtectedPermissions(requestedCustomPermissions);
        if (target.memberType() == ProjectMembership.MemberType.EXTERNAL
            && requestedPermissions.stream().anyMatch(permission ->
                "TEAM".equals(permission.moduleCode()) && !"VIEW".equals(permission.actionCode())
            )) {
            throw new BusinessException(
                "COLLAB_EXTERNAL_ROLE_PERMISSION_FORBIDDEN",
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
        requireWithinAuthorizationCeiling(actorPermissions, requestedCustomPermissions);
        var finalRoles = new ArrayList<>(requestedRoles);
        boolean authoritativeOwner = target.memberType() == ProjectMembership.MemberType.INTERNAL
            && coreMemberships.isActiveProjectAdmin(projectId, target.userId());
        if (authoritativeOwner) {
            ProjectRole ownerRole = currentRoles.stream()
                .filter(role -> SystemRoleCode.PROJECT_OWNER.code().equals(role.code()))
                .findFirst()
                .orElseGet(() -> roleRepository.requireByCode(projectId, SystemRoleCode.PROJECT_OWNER.code()));
            finalRoles.add(ownerRole);
        }
        finalRoles.sort(Comparator.comparing(ProjectRole::id));
        if (finalRoles.isEmpty()) {
            throw new BusinessException(
                "COLLAB_ROLE_REQUIRED",
                "有效成员至少需要保留一个协同角色",
                HttpStatus.BAD_REQUEST
            );
        }
        List<Long> beforeRoleIds = sortedRoleIds(currentRoles);
        List<Long> finalRoleIds = sortedRoleIds(finalRoles);
        if (beforeRoleIds.equals(finalRoleIds)) {
            return new MemberRolesUpdate(target, finalRoles);
        }
        roleRepository.replaceAssignments(projectId, targetMemberId, finalRoleIds, actorUserId);
        if (!membershipRepository.incrementAuthVersion(projectId, targetMemberId)) {
            throw memberNotFound();
        }
        sessionInvalidation.invalidateMember(projectId, targetMemberId);
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.MEMBER_ROLES_REPLACE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            targetMemberId,
            new ProjectAuditService.ChangeDetails(
                state("roleIds", beforeRoleIds),
                state("roleIds", finalRoleIds),
                reason,
                USER_TEAM_MANAGEMENT
            )
        );
        ProjectMembership updated = membershipRepository.findByProjectAndId(projectId, targetMemberId)
            .orElseThrow(ProjectTeamManagementService::memberNotFound);
        return new MemberRolesUpdate(updated, finalRoles);
    }

    @Transactional
    public ProjectRole createCustomRole(
        Long actorUserId,
        Long projectId,
        String name,
        String description,
        List<ProjectPermission> permissions
    ) {
        ProjectMembership actor = writeGuard.requireManager(actorUserId, projectId);
        List<ProjectPermission> requestedPermissions = normalizePermissions(permissions);
        rejectTeamManagementPermission(requestedPermissions);
        rejectProjectOwnerProtectedPermissions(requestedPermissions);
        requireWithinAuthorizationCeiling(
            roleRepository.findEffectivePermissions(projectId, actor.id()),
            requestedPermissions
        );
        ProjectRole created = roleRepository.createCustomRole(
            projectId,
            newResourceCode("CUSTOM"),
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
            created.id(),
            new ProjectAuditService.ChangeDetails(
                java.util.Map.of(),
                roleAuditState(created, requestedPermissions),
                null,
                USER_TEAM_MANAGEMENT
            )
        );
        return created;
    }

    @Transactional
    public ProjectRole updateCustomRole(
        Long actorUserId,
        Long projectId,
        Long roleId,
        String name,
        String description,
        List<ProjectPermission> permissions,
        String changeReason
    ) {
        ProjectMembership actor = writeGuard.requireManager(actorUserId, projectId);
        ProjectRole current = roleRepository.findByProjectAndIdForUpdate(projectId, roleId)
            .orElseThrow(ProjectTeamManagementService::roleNotFound);
        requireMutableCustomRole(current);
        String reason = requireChangeReason(changeReason);
        List<ProjectPermission> requestedPermissions = normalizePermissions(permissions);
        rejectTeamManagementPermission(requestedPermissions);
        rejectProjectOwnerProtectedPermissions(requestedPermissions);
        requireWithinAuthorizationCeiling(
            roleRepository.findEffectivePermissions(projectId, actor.id()),
            requestedPermissions
        );
        List<ProjectPermission> beforePermissions = roleRepository.findPermissionsForRoles(
            projectId,
            List.of(roleId)
        );
        ProjectRoleRepository.RoleUsage usage = roleRepository.lockUsage(projectId, roleId);
        if (usage.externalSubjectPresent()
            && requestedPermissions.stream().anyMatch(ProjectTeamManagementService::isExternalForbidden)) {
            throw new BusinessException(
                "COLLAB_EXTERNAL_ROLE_PERMISSION_FORBIDDEN",
                "外部成员或有效邀请使用的角色只能保留本人或明确共享范围",
                HttpStatus.CONFLICT
            );
        }
        ProjectRole updated = new ProjectRole(
            current.id(),
            current.projectId(),
            current.code(),
            normalizeRoleName(name),
            normalizeDescription(description),
            current.type(),
            current.status()
        );
        if (!roleRepository.updateCustomRole(
            projectId,
            roleId,
            updated.name(),
            updated.description(),
            requestedPermissions,
            actorUserId
        )) {
            throw roleNotFound();
        }
        if (!Set.copyOf(beforePermissions).equals(Set.copyOf(requestedPermissions))) {
            for (Long memberId : usage.activeMemberIds()) {
                if (!membershipRepository.incrementAuthVersion(projectId, memberId)) {
                    throw memberNotFound();
                }
                sessionInvalidation.invalidateMember(projectId, memberId);
            }
        }
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.CUSTOM_ROLE_UPDATE,
            ProjectAuditService.Target.PROJECT_ROLE,
            roleId,
            new ProjectAuditService.ChangeDetails(
                roleAuditState(current, beforePermissions),
                roleAuditState(updated, requestedPermissions),
                reason,
                USER_TEAM_MANAGEMENT
            )
        );
        return updated;
    }

    @Transactional
    public void disableCustomRole(
        Long actorUserId,
        Long projectId,
        Long roleId,
        String changeReason
    ) {
        writeGuard.requireManager(actorUserId, projectId);
        ProjectRole current = roleRepository.findByProjectAndIdForUpdate(projectId, roleId)
            .orElseThrow(ProjectTeamManagementService::roleNotFound);
        requireMutableCustomRole(current);
        String reason = requireChangeReason(changeReason);
        ProjectRoleRepository.RoleUsage usage = roleRepository.lockUsage(projectId, roleId);
        if (usage.inUse()) {
            throw new BusinessException(
                "COLLAB_ROLE_IN_USE",
                "该角色仍有成员或有效邀请使用",
                HttpStatus.CONFLICT
            );
        }
        List<ProjectPermission> permissions = roleRepository.findPermissionsForRoles(projectId, List.of(roleId));
        if (!roleRepository.disableCustomRole(projectId, roleId)) {
            throw roleNotFound();
        }
        ProjectRole disabled = new ProjectRole(
            current.id(),
            current.projectId(),
            current.code(),
            current.name(),
            current.description(),
            current.type(),
            ProjectRole.Status.DISABLED
        );
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.CUSTOM_ROLE_DISABLE,
            ProjectAuditService.Target.PROJECT_ROLE,
            roleId,
            new ProjectAuditService.ChangeDetails(
                roleAuditState(current, permissions),
                roleAuditState(disabled, permissions),
                reason,
                USER_TEAM_MANAGEMENT
            )
        );
    }

    @Transactional
    public ProjectUnit createUnit(
        Long actorUserId,
        Long projectId,
        String name,
        String unitType
    ) {
        writeGuard.requireManager(actorUserId, projectId);
        ProjectUnit created = unitRepository.create(
            projectId,
            newResourceCode("UNIT"),
            normalizeUnitName(name),
            parseUnitType(unitType),
            actorUserId
        );
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.PROJECT_UNIT_CREATE,
            ProjectAuditService.Target.PROJECT_UNIT,
            created.id(),
            new ProjectAuditService.ChangeDetails(
                java.util.Map.of(),
                unitAuditState(created),
                null,
                USER_TEAM_MANAGEMENT
            )
        );
        return created;
    }

    @Transactional
    public ProjectUnit updateUnit(
        Long actorUserId,
        Long projectId,
        Long unitId,
        String name,
        String unitType
    ) {
        writeGuard.requireManager(actorUserId, projectId);
        ProjectUnit current = unitRepository.findByProjectAndIdForUpdate(projectId, unitId)
            .filter(unit -> unit.status() == ProjectUnit.Status.ACTIVE)
            .orElseThrow(ProjectTeamManagementService::unitNotFound);
        ProjectUnit updated = new ProjectUnit(
            current.id(),
            current.projectId(),
            current.code(),
            normalizeUnitName(name),
            parseUnitType(unitType),
            current.status()
        );
        if (current.name().equals(updated.name()) && current.type() == updated.type()) {
            return current;
        }
        if (!unitRepository.update(projectId, unitId, updated.name(), updated.type())) {
            throw unitNotFound();
        }
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.PROJECT_UNIT_UPDATE,
            ProjectAuditService.Target.PROJECT_UNIT,
            unitId,
            new ProjectAuditService.ChangeDetails(
                unitAuditState(current),
                unitAuditState(updated),
                null,
                USER_TEAM_MANAGEMENT
            )
        );
        return updated;
    }

    @Transactional
    public void disableUnit(Long actorUserId, Long projectId, Long unitId) {
        writeGuard.requireManager(actorUserId, projectId);
        ProjectUnit current = unitRepository.findByProjectAndIdForUpdate(projectId, unitId)
            .filter(unit -> unit.status() == ProjectUnit.Status.ACTIVE)
            .orElseThrow(ProjectTeamManagementService::unitNotFound);
        ProjectUnitRepository.UnitUsage usage = unitRepository.lockUsage(projectId, unitId);
        if (usage.inUse()) {
            throw new BusinessException(
                "COLLAB_UNIT_IN_USE",
                "该单位仍有关联成员或有效邀请",
                HttpStatus.CONFLICT
            );
        }
        if (!unitRepository.disable(projectId, unitId)) {
            throw unitNotFound();
        }
        ProjectUnit disabled = new ProjectUnit(
            current.id(),
            current.projectId(),
            current.code(),
            current.name(),
            current.type(),
            ProjectUnit.Status.DISABLED
        );
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.PROJECT_UNIT_DISABLE,
            ProjectAuditService.Target.PROJECT_UNIT,
            unitId,
            new ProjectAuditService.ChangeDetails(
                unitAuditState(current),
                unitAuditState(disabled),
                null,
                USER_TEAM_MANAGEMENT
            )
        );
    }

    @Transactional
    public void disableMember(
        Long actorUserId,
        Long projectId,
        Long targetMemberId,
        String changeReason
    ) {
        writeGuard.requireManager(actorUserId, projectId);
        ProjectMembership target = membershipRepository.findByProjectAndIdForUpdate(projectId, targetMemberId)
            .filter(ProjectMembership::isActive)
            .orElseThrow(ProjectTeamManagementService::memberNotFound);
        if (target.memberType() == ProjectMembership.MemberType.INTERNAL) {
            throw new BusinessException(
                "COLLAB_INTERNAL_MEMBER_MANAGED_BY_PROJECT_PLATFORM",
                "内部员工由项目管理平台管理，不能在协同端停用",
                HttpStatus.CONFLICT
            );
        }
        String reason = requireChangeReason(changeReason);
        if (!membershipRepository.disable(projectId, targetMemberId)) {
            throw memberNotFound();
        }
        sessionInvalidation.invalidateMember(projectId, targetMemberId);
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.MEMBER_DISABLE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            targetMemberId,
            new ProjectAuditService.ChangeDetails(
                state("status", ProjectMembership.Status.ACTIVE.name()),
                state("status", ProjectMembership.Status.DISABLED.name()),
                reason,
                USER_TEAM_MANAGEMENT
            )
        );
    }

    private static List<Long> normalizeConfigurableRoleIds(List<Long> roleIds) {
        if (roleIds == null || roleIds.stream().anyMatch(java.util.Objects::isNull)) {
            throw roleNotFound();
        }
        return new LinkedHashSet<>(roleIds).stream().sorted().toList();
    }

    private List<ProjectRole> lockRequestedRoles(Long projectId, List<Long> roleIds) {
        return roleIds.stream()
            .map(roleId -> roleRepository.findByProjectAndIdForUpdate(projectId, roleId)
                .filter(role -> role.status() == ProjectRole.Status.ACTIVE)
                .orElseThrow(ProjectTeamManagementService::roleNotFound))
            .toList();
    }

    private static List<Long> sortedRoleIds(List<ProjectRole> roles) {
        return roles.stream().map(ProjectRole::id).distinct().sorted().toList();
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

    private static void rejectTeamManagementPermission(List<ProjectPermission> permissions) {
        if (permissions.stream().anyMatch(permission ->
            "TEAM".equals(permission.moduleCode()) && "MANAGE".equals(permission.actionCode())
        )) {
            throw new BusinessException(
                "COLLAB_PERMISSION_ESCALATION_FORBIDDEN",
                "自定义角色不能包含项目团队管理权限",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private static void rejectProjectOwnerProtectedPermissions(List<ProjectPermission> permissions) {
        if (permissions.stream().anyMatch(permission ->
            PROJECT_OWNER_PROTECTED_PERMISSIONS.contains(
                permission.moduleCode() + ":" + permission.actionCode()
            )
        )) {
            throw new BusinessException(
                "COLLAB_PROTECTED_PERMISSION_FORBIDDEN",
                "自定义角色不能包含项目负责人专属权限",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private static boolean isExternalForbidden(ProjectPermission permission) {
        boolean forbiddenTeamAction = "TEAM".equals(permission.moduleCode())
            && !"VIEW".equals(permission.actionCode());
        boolean forbiddenScope = permission.dataScope() != DataScope.SELF
            && permission.dataScope() != DataScope.SHARED;
        return forbiddenTeamAction || forbiddenScope;
    }

    private static void requireMutableCustomRole(ProjectRole role) {
        if (role.type() == ProjectRole.Type.SYSTEM) {
            throw new BusinessException(
                "COLLAB_SYSTEM_ROLE_IMMUTABLE",
                "系统角色不能编辑或停用",
                HttpStatus.CONFLICT
            );
        }
        if (role.status() != ProjectRole.Status.ACTIVE) {
            throw roleNotFound();
        }
    }

    private static String newResourceCode(String prefix) {
        return prefix + "_" + safeResourceSuffix(UUID.randomUUID());
    }

    static String safeResourceSuffix(UUID value) {
        String raw = value.toString().replace("-", "").toUpperCase(Locale.ROOT);
        StringBuilder safe = new StringBuilder(raw.length());
        for (int index = 0; index < raw.length(); index += 1) {
            char character = raw.charAt(index);
            if ((index + 1) % 8 == 0 && Character.isDigit(character)) {
                character = (char) ('A' + ((character - '0') % 6));
            }
            safe.append(character);
        }
        return safe.toString();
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

    private static String normalizeUnitName(String name) {
        String normalized = name == null ? "" : name.trim();
        if (normalized.isEmpty() || normalized.length() > 255) {
            throw new BusinessException(
                "COLLAB_UNIT_NAME_INVALID",
                "项目单位名称不合法",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private static ProjectUnit.Type parseUnitType(String unitType) {
        String normalized = unitType == null ? "" : unitType.trim().toUpperCase(Locale.ROOT);
        try {
            return ProjectUnit.Type.valueOf(normalized);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(
                "COLLAB_UNIT_TYPE_INVALID",
                "项目单位类型不合法",
                HttpStatus.BAD_REQUEST
            );
        }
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

    private static String requireChangeReason(String reason) {
        String normalized = reason == null ? "" : reason.trim();
        if (normalized.isEmpty() || normalized.length() > 256) {
            throw new BusinessException(
                "COLLAB_CHANGE_REASON_REQUIRED",
                "请填写不超过 256 个字符的变更原因",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private static java.util.Map<String, Object> state(String key, Object value) {
        var state = new LinkedHashMap<String, Object>();
        state.put(key, value);
        return state;
    }

    private static java.util.Map<String, Object> roleAuditState(
        ProjectRole role,
        List<ProjectPermission> permissions
    ) {
        var state = new LinkedHashMap<String, Object>();
        state.put("code", role.code());
        state.put("status", role.status().name());
        state.put("permissions", permissions.stream().map(ProjectTeamManagementService::permissionKey).sorted().toList());
        return state;
    }

    private static String permissionKey(ProjectPermission permission) {
        return permission.moduleCode() + ":" + permission.actionCode() + ":" + permission.dataScope().name();
    }

    private static java.util.Map<String, Object> unitAuditState(ProjectUnit unit) {
        var state = new LinkedHashMap<String, Object>();
        state.put("code", unit.code());
        state.put("type", unit.type().name());
        state.put("status", unit.status().name());
        return state;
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

    private static BusinessException unitNotFound() {
        return new BusinessException(
            "COLLAB_UNIT_NOT_FOUND",
            "当前项目单位不存在或已失效",
            HttpStatus.NOT_FOUND
        );
    }

    public record MemberRolesUpdate(ProjectMembership member, List<ProjectRole> roles) {

        public MemberRolesUpdate {
            roles = List.copyOf(roles);
        }
    }
}
