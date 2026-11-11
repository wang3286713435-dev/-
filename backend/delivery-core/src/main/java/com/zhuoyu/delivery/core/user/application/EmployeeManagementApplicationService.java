package com.zhuoyu.delivery.core.user.application;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import com.zhuoyu.delivery.core.user.dto.AssignableProjectResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeeCreateRequest;
import com.zhuoyu.delivery.core.user.dto.EmployeeDetailResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleItem;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleUpdateRequest;
import com.zhuoyu.delivery.core.user.dto.EmployeeStatusUpdateRequest;
import com.zhuoyu.delivery.core.user.dto.EmployeeSummaryResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeeSystemRoleUpdateRequest;
import com.zhuoyu.delivery.core.user.dto.ProjectRoleOptionResponse;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository.EmployeeBaseRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeManagementApplicationService {

    @org.springframework.beans.factory.annotation.Value("${delivery.authorization.simple-project-membership:false}")
    private boolean simpleProjectMembership;

    private static final Set<String> ALLOWED_USER_STATUS = Set.of("ACTIVE", "DISABLED");

    private final EmployeeManagementRepository employeeManagementRepository;
    private final AuditLogApplicationService auditLogApplicationService;
    private final PasswordEncoder passwordEncoder;
    private final SystemRoleApplicationService systemRoles;
    private final UnifiedSessionRevocationService sessionRevocations;
    private final AuthorizationMutationLockService authorizationLocks;

    public EmployeeManagementApplicationService(
        EmployeeManagementRepository employeeManagementRepository,
        AuditLogApplicationService auditLogApplicationService,
        PasswordEncoder passwordEncoder,
        SystemRoleApplicationService systemRoles,
        UnifiedSessionRevocationService sessionRevocations,
        AuthorizationMutationLockService authorizationLocks
    ) {
        this.employeeManagementRepository = employeeManagementRepository;
        this.auditLogApplicationService = auditLogApplicationService;
        this.passwordEncoder = passwordEncoder;
        this.systemRoles = systemRoles;
        this.sessionRevocations = sessionRevocations;
        this.authorizationLocks = authorizationLocks;
    }

    public List<EmployeeSummaryResponse> listEmployees(Long operatorId, String keyword, String status) {
        requireManagementPermission(operatorId);
        String normalizedStatus = normalizeStatusFilter(status);
        return employeeManagementRepository.searchEmployees(keyword, normalizedStatus);
    }

    public EmployeeDetailResponse getEmployee(Long operatorId, Long userId) {
        requireManagementPermission(operatorId);
        return getEmployeeDetail(userId);
    }

    public PreparedProjectRoleChange prepareProjectRoleChange(
        Long operatorId,
        Long userId,
        List<EmployeeProjectRoleItem> requestedAssignments
    ) {
        requireEmployee(operatorId);
        systemRoles.requireCanManageEmployee(operatorId, userId);
        EmployeeBaseRecord user = requireEmployee(userId);
        if (!"ACTIVE".equals(user.status())) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_TARGET_INVALID",
                "只能修改启用中的公司员工授权",
                HttpStatus.BAD_REQUEST
            );
        }
        List<EmployeeProjectRoleItem> assignments = normalizeAssignments(requestedAssignments);
        if (!simpleProjectMembership && operatorId.equals(userId) && assignments.isEmpty()) {
            throw new BusinessException(
                "CORE_PROJECT_ROLE_SELF_CLEAR_FORBIDDEN",
                "不能清空自己的全部项目权限",
                HttpStatus.FORBIDDEN
            );
        }
        validateAssignments(assignments);
        List<String> requestedRoleCodes = assignments.stream()
            .map(EmployeeProjectRoleItem::roleCode)
            .distinct()
            .sorted()
            .toList();
        Map<String, Long> roleIds = employeeManagementRepository
            .resolveActiveTemplateRoleIds(requestedRoleCodes);
        if (!roleIds.keySet().containsAll(requestedRoleCodes)) {
            throw new BusinessException(
                "CORE_PROJECT_ROLE_INVALID",
                "项目角色不存在或已停用",
                HttpStatus.BAD_REQUEST
            );
        }
        List<EmployeeProjectRoleItem> canonicalAssignments = assignments.stream()
            .sorted(java.util.Comparator
                .comparing(EmployeeProjectRoleItem::projectId)
                .thenComparing(EmployeeProjectRoleItem::roleCode))
            .toList();
        String canonicalRequest = canonicalAssignments.stream()
            .map(item -> item.projectId() + ":" + item.roleCode())
            .collect(java.util.stream.Collectors.joining(";"));
        String requestDigest = WebSessionSecrets.sha256Base64Url(
            AuthorizationChangeApplicationService.EMPLOYEE_PROJECT_ROLES
                + "|" + userId + "|" + canonicalRequest
        );
        var summary = new AuthorizationChangeSummary(
            AuthorizationChangeApplicationService.EMPLOYEE_PROJECT_ROLES,
            userId,
            user.displayName(),
            (int) canonicalAssignments.stream()
                .map(EmployeeProjectRoleItem::projectId)
                .distinct()
                .count(),
            canonicalAssignments.size(),
            requestedRoleCodes
        );
        return new PreparedProjectRoleChange(
            userId,
            user.authVersion(),
            canonicalAssignments,
            requestDigest,
            summary
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeDetailResponse createEmployee(Long operatorId, EmployeeCreateRequest request) {
        requireManagementPermission(operatorId);
        String username = normalizeUsername(request.username());
        String phoneNumber = normalizePhoneNumber(request.phoneNumber());
        String displayName = request.displayName().trim();
        String departmentName = request.departmentName() == null || request.departmentName().isBlank()
            ? null
            : request.departmentName().trim();
        systemRoles.lockManagementWrite(operatorId, List.of());
        Long organizationUnitId = departmentName == null
            ? null
            : employeeManagementRepository.findOrCreateActiveOrganizationUnitId(departmentName)
                .orElseThrow(() -> new BusinessException(
                    "CORE_ORGANIZATION_UNIT_UNAVAILABLE",
                    "所选部门已停用或不可用，请由超级管理员检查部门设置",
                    HttpStatus.CONFLICT
                ));
        Long userId;
        try {
            userId = employeeManagementRepository.insertEmployee(
                username,
                phoneNumber,
                passwordEncoder.encode(request.password()),
                displayName,
                departmentName,
                organizationUnitId,
                operatorId
            );
        } catch (DuplicateKeyException exception) {
            throw new BusinessException("CORE_AUTH_ACCOUNT_DUPLICATED", "用户名或手机号已存在", HttpStatus.CONFLICT);
        }
        auditLogApplicationService.record(
            null,
            "core.user.create",
            "USER",
            String.valueOf(userId),
            operatorId,
            Map.of("username", username, "phoneNumber", phoneNumber, "projectAuthorized", false)
        );
        return getEmployeeDetail(userId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeDetailResponse updateStatus(Long operatorId, Long userId, EmployeeStatusUpdateRequest request) {
        requireManagementPermission(operatorId);
        if (operatorId.equals(userId)) {
            throw new BusinessException("CORE_USER_SELF_DISABLE_FORBIDDEN", "不能停用自己的账号", HttpStatus.FORBIDDEN);
        }
        String status = normalizeRequired(request.status(), "账号状态不能为空");
        if (!ALLOWED_USER_STATUS.contains(status)) {
            throw new BusinessException("CORE_USER_STATUS_INVALID", "账号状态只能是 ACTIVE 或 DISABLED", HttpStatus.BAD_REQUEST);
        }
        systemRoles.lockManagementWrite(operatorId, List.of(userId));
        EmployeeBaseRecord user = requireEmployee(userId);
        if (status.equals(user.status())) {
            return getEmployeeDetail(userId);
        }
        systemRoles.lockAccountStateChange(userId, "ACTIVE".equals(status));
        employeeManagementRepository.updateUserStatus(userId, status, operatorId);
        if ("DISABLED".equals(status)) {
            sessionRevocations.revokeAllTerminals(
                userId,
                operatorId,
                "ACCOUNT_DISABLED"
            );
        }
        auditLogApplicationService.record(
            null,
            "core.user.status.update",
            "USER",
            String.valueOf(userId),
            operatorId,
            Map.of("username", user.username(), "fromStatus", user.status(), "toStatus", status)
        );
        return getEmployeeDetail(userId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteEmployee(Long operatorId, Long userId) {
        requireManagementPermission(operatorId);
        if (operatorId.equals(userId)) {
            throw new BusinessException("CORE_USER_SELF_DELETE_FORBIDDEN", "不能删除自己的账号", HttpStatus.FORBIDDEN);
        }
        systemRoles.lockManagementWrite(operatorId, List.of(userId));
        systemRoles.lockAccountDeletion(userId);
        EmployeeBaseRecord user = requireEmployee(userId);
        sessionRevocations.revokeAllTerminals(
            userId,
            operatorId,
            "ACCOUNT_DELETED"
        );
        employeeManagementRepository.softDeleteUser(userId, operatorId);
        auditLogApplicationService.record(
            null,
            "core.user.delete",
            "USER",
            String.valueOf(userId),
            operatorId,
            Map.of("username", user.username(), "phoneNumber", user.phoneNumber() == null ? "" : user.phoneNumber())
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeDetailResponse updateProjectRoles(
        Long operatorId,
        Long userId,
        EmployeeProjectRoleUpdateRequest request
    ) {
        requireManagementPermission(operatorId);
        if (!request.confirmed()) {
            throw new BusinessException(
                "CORE_PROJECT_ROLE_CONFIRMATION_REQUIRED",
                "修改项目角色需要明确确认",
                HttpStatus.BAD_REQUEST
            );
        }
        PreparedProjectRoleChange prepared = prepareProjectRoleChange(
            operatorId,
            userId,
            request.assignments()
        );
        return applyPreparedProjectRoleChange(
            operatorId,
            prepared,
            prepared.targetAuthVersion()
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeDetailResponse applyPreparedProjectRoleChange(
        Long operatorId,
        PreparedProjectRoleChange prepared,
        long expectedAuthVersion
    ) {
        requireManagementPermission(operatorId);
        Long userId = prepared.targetUserId();
        List<EmployeeProjectRoleItem> assignments = prepared.assignments();
        List<String> requestedRoleCodes = assignments.stream()
            .map(EmployeeProjectRoleItem::roleCode)
            .distinct()
            .toList();
        Map<String, Long> roleIds = employeeManagementRepository
            .resolveActiveTemplateRoleIds(requestedRoleCodes);
        if (!roleIds.keySet().containsAll(requestedRoleCodes)) {
            throw new BusinessException(
                "CORE_PROJECT_ROLE_INVALID",
                "项目角色不存在或已停用",
                HttpStatus.BAD_REQUEST
            );
        }
        systemRoles.lockManagementWrite(operatorId, List.of(userId));
        authorizationLocks.lockProjectRoleChange(
            userId,
            assignments.stream().map(EmployeeProjectRoleItem::projectId).toList(),
            roleIds.values()
        );
        EmployeeBaseRecord user = requireEmployee(userId);
        if (user.authVersion() != expectedAuthVersion) {
            throw new BusinessException(
                "CORE_AUTHORIZATION_VERSION_CONFLICT",
                "员工权限已被其他操作更新，请刷新后重试",
                HttpStatus.CONFLICT
            );
        }
        employeeManagementRepository.replaceProjectRoles(userId, assignments, roleIds, operatorId);
        systemRoles.invalidateAuthorizationSessions(userId, operatorId);
        auditLogApplicationService.record(
            null,
            "core.user.project_roles.update",
            "USER",
            String.valueOf(userId),
            operatorId,
            Map.of(
                "username", user.username(),
                "assignmentCount", assignments.size(),
                "projectCount", assignments.stream().map(EmployeeProjectRoleItem::projectId).distinct().count(),
                "projectIds", assignments.stream().map(EmployeeProjectRoleItem::projectId).distinct().toList(),
                "roleCodes", requestedRoleCodes
            )
        );
        return getEmployeeDetail(userId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void setProjectMembership(Long operatorId, Long userId, Long projectId, boolean assigned) {
        systemRoles.requireSuperAdmin(operatorId);
        if (!simpleProjectMembership) {
            throw new BusinessException("CORE_SIMPLE_MEMBERSHIP_REQUIRED", "当前未启用简化项目成员模式", HttpStatus.CONFLICT);
        }
        Map<String, Long> roleIds = employeeManagementRepository.resolveActiveTemplateRoleIds(List.of("DELIVERY_MEMBER"));
        Long roleId = roleIds.get("DELIVERY_MEMBER");
        if (roleId == null) {
            throw new BusinessException("CORE_PROJECT_ROLE_INVALID", "项目成员模板尚未就绪", HttpStatus.CONFLICT);
        }
        systemRoles.lockManagementWrite(operatorId, List.of(userId));
        authorizationLocks.lockProjectRoleChange(userId, List.of(projectId), List.of(roleId));
        EmployeeBaseRecord user = requireEmployee(userId);
        if (!"ACTIVE".equals(user.status()) || systemRoles.isSuperAdmin(userId)) {
            throw new BusinessException("CORE_PROJECT_MEMBER_TARGET_INVALID", "只能邀请或移除有效普通员工", HttpStatus.BAD_REQUEST);
        }
        var current = employeeManagementRepository.findProjectRoleAssignments(userId).stream()
            .filter(item -> projectId.equals(item.projectId())).toList();
        if ((!assigned && current.isEmpty()) || (assigned && current.size() == 1
            && "DELIVERY_MEMBER".equals(current.getFirst().roleCode()))) return;
        employeeManagementRepository.replaceSingleProjectMembership(userId, projectId, roleId, assigned, operatorId);
        systemRoles.invalidateAuthorizationSessions(userId, operatorId);
        auditLogApplicationService.record(projectId, "core.project.membership.update", "USER", String.valueOf(userId),
            operatorId, Map.of("assigned", assigned));
    }

    public List<AssignableProjectResponse> listAssignableProjects(Long operatorId) {
        requireManagementPermission(operatorId);
        return employeeManagementRepository.findAllActiveProjects();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeDetailResponse updateSystemRoles(
        Long operatorId,
        Long userId,
        EmployeeSystemRoleUpdateRequest request
    ) {
        EmployeeBaseRecord user = requireEmployee(userId);
        List<String> roleCodes = systemRoles.updateSuperAdmin(
            operatorId,
            userId,
            Boolean.TRUE.equals(request.superAdmin()),
            request.confirmed()
        );
        auditLogApplicationService.record(
            null,
            "core.user.system_roles.update",
            "USER",
            String.valueOf(userId),
            operatorId,
            Map.of(
                "username", user.username(),
                "systemRoleCodes", roleCodes
            )
        );
        return getEmployeeDetail(userId);
    }

    public List<ProjectRoleOptionResponse> listProjectRoleOptions(Long operatorId) {
        requireManagementPermission(operatorId);
        if (simpleProjectMembership) {
            return List.of(new ProjectRoleOptionResponse("DELIVERY_MEMBER", "项目成员", "可浏览、预览、下载、上传和整理已加入项目的文件"));
        }
        return employeeManagementRepository.findActiveTemplateRoleOptions();
    }

    private void requireManagementPermission(Long operatorId) {
        requireEmployee(operatorId);
        systemRoles.requireManagement(operatorId);
    }

    private EmployeeDetailResponse getEmployeeDetail(Long userId) {
        EmployeeBaseRecord user = requireEmployee(userId);
        return new EmployeeDetailResponse(
            user.userId(),
            user.username(),
            user.phoneNumber(),
            user.displayName(),
            user.departmentName(),
            user.status(),
            user.lastLoginAt(),
            user.createdAt(),
            user.updatedAt(),
            employeeManagementRepository.findProjectRoleAssignments(userId),
            systemRoles.listSystemRoleCodes(userId),
            systemRoles.listDirectSystemRoleCodes(userId)
        );
    }

    private EmployeeBaseRecord requireEmployee(Long userId) {
        return employeeManagementRepository.findEmployeeBase(userId)
            .orElseThrow(() -> new BusinessException("CORE_USER_NOT_FOUND", "员工账号不存在", HttpStatus.NOT_FOUND));
    }

    private List<EmployeeProjectRoleItem> normalizeAssignments(List<EmployeeProjectRoleItem> requestedAssignments) {
        if (requestedAssignments == null) {
            return List.of();
        }
        List<EmployeeProjectRoleItem> normalized = new ArrayList<>();
        Set<Long> seenProjectIds = new LinkedHashSet<>();
        for (EmployeeProjectRoleItem requested : requestedAssignments) {
            if (requested.projectId() == null) {
                throw new BusinessException("CORE_PROJECT_ROLE_PROJECT_REQUIRED", "请选择授权项目", HttpStatus.BAD_REQUEST);
            }
            if (!seenProjectIds.add(requested.projectId())) {
                throw new BusinessException("CORE_PROJECT_ROLE_DUPLICATED", "同一项目请在一个角色组中配置", HttpStatus.BAD_REQUEST);
            }
            if (simpleProjectMembership) {
                normalized.add(new EmployeeProjectRoleItem(requested.projectId(), "DELIVERY_MEMBER"));
                continue;
            }
            List<String> roleCodes = requested.requestedRoleCodes().stream()
                .map(roleCode -> normalizeRequired(roleCode, "请选择项目角色"))
                .toList();
            if (roleCodes.isEmpty()) {
                throw new BusinessException("CORE_REQUEST_INVALID", "请选择项目角色", HttpStatus.BAD_REQUEST);
            }
            if (new LinkedHashSet<>(roleCodes).size() != roleCodes.size()) {
                throw new BusinessException("CORE_PROJECT_ROLE_DUPLICATED", "同一项目不能重复选择相同角色", HttpStatus.BAD_REQUEST);
            }
            roleCodes.forEach(roleCode -> normalized.add(new EmployeeProjectRoleItem(requested.projectId(), roleCode)));
        }
        return List.copyOf(normalized);
    }

    private void validateAssignments(List<EmployeeProjectRoleItem> assignments) {
        Set<Long> assignableProjectIds = new LinkedHashSet<>(employeeManagementRepository.findAllActiveProjectIds());
        for (EmployeeProjectRoleItem item : assignments) {
            if (!assignableProjectIds.contains(item.projectId())) {
                throw new BusinessException("CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN", "只能授权当前可用项目", HttpStatus.FORBIDDEN);
            }
        }
    }

    private String normalizeStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String normalized = status.trim().toUpperCase();
        if (!ALLOWED_USER_STATUS.contains(normalized)) {
            throw new BusinessException("CORE_USER_STATUS_INVALID", "账号状态只能是 ACTIVE 或 DISABLED", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeRequired(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException("CORE_REQUEST_INVALID", message, HttpStatus.BAD_REQUEST);
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private String normalizePhoneNumber(String value) {
        String phoneNumber = normalizeRequired(value, "请输入手机号");
        if (!phoneNumber.matches("^1[3-9]\\d{9}$")) {
            throw new BusinessException("CORE_AUTH_PHONE_INVALID", "请输入有效的手机号", HttpStatus.BAD_REQUEST);
        }
        return phoneNumber;
    }

    private String normalizeUsername(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException("CORE_REQUEST_INVALID", "请输入用户名", HttpStatus.BAD_REQUEST);
        }
        String username = value.trim();
        if (!username.matches("^[A-Za-z][A-Za-z0-9._-]{2,31}$")) {
            throw new BusinessException(
                "CORE_AUTH_USERNAME_INVALID",
                "用户名需以字母开头，支持字母、数字、点、下划线和短横线，长度 3-32 位",
                HttpStatus.BAD_REQUEST
            );
        }
        return username;
    }
}
