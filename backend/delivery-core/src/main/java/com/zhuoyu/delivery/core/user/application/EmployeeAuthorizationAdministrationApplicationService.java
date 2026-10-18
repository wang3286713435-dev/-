package com.zhuoyu.delivery.core.user.application;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import com.zhuoyu.delivery.core.user.dto.EmployeeAuthorizationExceptionsResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeeDetailResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeePermissionDenialItem;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectDenialItem;
import com.zhuoyu.delivery.core.user.repository.AuthorizationExceptionRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeAuthorizationAdministrationApplicationService {

    private final EmployeeManagementRepository employees;
    private final AuthorizationExceptionRepository exceptions;
    private final EmployeeManagementApplicationService employeeManagement;
    private final SystemRoleApplicationService systemRoles;
    private final AuditLogApplicationService audit;

    public EmployeeAuthorizationAdministrationApplicationService(
        EmployeeManagementRepository employees,
        AuthorizationExceptionRepository exceptions,
        EmployeeManagementApplicationService employeeManagement,
        SystemRoleApplicationService systemRoles,
        AuditLogApplicationService audit
    ) {
        this.employees = employees;
        this.exceptions = exceptions;
        this.employeeManagement = employeeManagement;
        this.systemRoles = systemRoles;
        this.audit = audit;
    }

    public EmployeeAuthorizationExceptionsResponse getExceptions(
        Long operatorId,
        Long userId
    ) {
        systemRoles.requireManagement(operatorId);
        var employee = requireEmployee(userId);
        return new EmployeeAuthorizationExceptionsResponse(
            employee.userId(),
            employee.authVersion(),
            exceptions.findProjectDenials(userId),
            exceptions.findPermissionDenials(userId)
        );
    }

    public PreparedEmployeeDenialChange prepare(
        Long operatorId,
        Long userId,
        List<EmployeeProjectDenialItem> requestedProjectDenials,
        List<EmployeePermissionDenialItem> requestedPermissionDenials
    ) {
        requireEmployee(operatorId);
        systemRoles.requireCanManageEmployee(operatorId, userId);
        if (systemRoles.isSuperAdmin(userId)) {
            throw new BusinessException(
                "CORE_SUPER_ADMIN_DENIAL_FORBIDDEN",
                "超级管理员不适用个人权限禁用",
                HttpStatus.BAD_REQUEST
            );
        }
        var employee = requireEmployee(userId);
        if (!"ACTIVE".equals(employee.status())) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_TARGET_INVALID",
                "只能修改启用中的公司员工授权",
                HttpStatus.BAD_REQUEST
            );
        }
        List<EmployeeProjectDenialItem> projectDenials = normalizeProjectDenials(
            requestedProjectDenials
        );
        List<EmployeePermissionDenialItem> permissionDenials = normalizePermissionDenials(
            requestedPermissionDenials
        );
        validateReferences(projectDenials, permissionDenials);
        String canonical = java.util.stream.Stream.concat(
                projectDenials.stream().map(item ->
                    "PROJECT:" + item.projectId() + ":" + item.reason()),
                permissionDenials.stream().map(item ->
                    "PERMISSION:" + item.permissionCode() + ":"
                        + (item.projectId() == null ? "ALL" : item.projectId())
                        + ":" + item.reason())
            )
            .collect(Collectors.joining(";"));
        String digest = WebSessionSecrets.sha256Base64Url(
            AuthorizationChangeApplicationService.EMPLOYEE_DENIALS
                + "|" + userId + "|" + canonical
        );
        List<String> permissionCodes = permissionDenials.stream()
            .map(EmployeePermissionDenialItem::permissionCode)
            .distinct()
            .sorted()
            .toList();
        return new PreparedEmployeeDenialChange(
            userId,
            employee.authVersion(),
            projectDenials,
            permissionDenials,
            digest,
            new AuthorizationChangeSummary(
                AuthorizationChangeApplicationService.EMPLOYEE_DENIALS,
                userId,
                employee.displayName(),
                projectDenials.size(),
                permissionDenials.size(),
                permissionCodes
            )
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeDetailResponse apply(
        Long operatorId,
        PreparedEmployeeDenialChange prepared,
        long expectedAuthVersion
    ) {
        Long userId = prepared.targetUserId();
        systemRoles.lockManagementWrite(operatorId, List.of(userId));
        systemRoles.requireCanManageEmployee(operatorId, userId);
        var employee = requireEmployee(userId);
        if (employee.authVersion() != expectedAuthVersion) {
            throw new BusinessException(
                "CORE_AUTHORIZATION_VERSION_CONFLICT",
                "员工权限已被其他操作更新，请刷新后重试",
                HttpStatus.CONFLICT
            );
        }
        Map<String, Long> permissionIds = exceptions.findActivePermissionIds(
            prepared.permissionDenials().stream()
                .map(EmployeePermissionDenialItem::permissionCode)
                .distinct()
                .toList()
        );
        if (permissionIds.size() != prepared.permissionDenials().stream()
            .map(EmployeePermissionDenialItem::permissionCode).distinct().count()) {
            throw new BusinessException(
                "CORE_PERMISSION_INVALID",
                "禁用功能不存在或已停用",
                HttpStatus.BAD_REQUEST
            );
        }
        exceptions.replaceProjectDenials(
            userId,
            prepared.projectDenials(),
            operatorId
        );
        exceptions.replacePermissionDenials(
            userId,
            prepared.permissionDenials(),
            permissionIds,
            operatorId
        );
        systemRoles.invalidateAuthorizationSessions(
            userId,
            operatorId,
            "AUTHORIZATION_DENIAL_CHANGED"
        );
        audit.record(
            null,
            "core.user.authorization_denials.update",
            "USER",
            String.valueOf(userId),
            operatorId,
            Map.of(
                "projectIds", prepared.projectDenials().stream()
                    .map(EmployeeProjectDenialItem::projectId).toList(),
                "permissionCodes", prepared.permissionDenials().stream()
                    .map(EmployeePermissionDenialItem::permissionCode).distinct().toList(),
                "projectDenialCount", prepared.projectDenials().size(),
                "permissionDenialCount", prepared.permissionDenials().size()
            )
        );
        return employeeManagement.getEmployee(operatorId, userId);
    }

    private void validateReferences(
        List<EmployeeProjectDenialItem> projectDenials,
        List<EmployeePermissionDenialItem> permissionDenials
    ) {
        Set<Long> requestedProjects = java.util.stream.Stream.concat(
                projectDenials.stream().map(EmployeeProjectDenialItem::projectId),
                permissionDenials.stream()
                    .map(EmployeePermissionDenialItem::projectId)
                    .filter(java.util.Objects::nonNull)
            )
            .collect(Collectors.toSet());
        if (!exceptions.findActiveProjectIds(requestedProjects).containsAll(requestedProjects)) {
            throw new BusinessException(
                "CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN",
                "只能配置当前可用项目",
                HttpStatus.BAD_REQUEST
            );
        }
        Set<String> permissionCodes = permissionDenials.stream()
            .map(EmployeePermissionDenialItem::permissionCode)
            .collect(Collectors.toSet());
        if (!exceptions.findActivePermissionIds(permissionCodes).keySet().containsAll(permissionCodes)) {
            throw new BusinessException(
                "CORE_PERMISSION_INVALID",
                "禁用功能不存在或已停用",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private static List<EmployeeProjectDenialItem> normalizeProjectDenials(
        List<EmployeeProjectDenialItem> requested
    ) {
        if (requested == null) {
            return List.of();
        }
        Set<Long> seen = new LinkedHashSet<>();
        return requested.stream()
            .map(item -> new EmployeeProjectDenialItem(
                item.projectId(),
                normalizeReason(item.reason())
            ))
            .peek(item -> {
                if (!seen.add(item.projectId())) {
                    throw duplicateDenial();
                }
            })
            .sorted(Comparator.comparing(EmployeeProjectDenialItem::projectId))
            .toList();
    }

    private static List<EmployeePermissionDenialItem> normalizePermissionDenials(
        List<EmployeePermissionDenialItem> requested
    ) {
        if (requested == null) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        return requested.stream()
            .map(item -> new EmployeePermissionDenialItem(
                normalizeCode(item.permissionCode()),
                item.projectId(),
                normalizeReason(item.reason())
            ))
            .peek(item -> {
                String key = item.permissionCode() + ":"
                    + (item.projectId() == null ? "ALL" : item.projectId());
                if (!seen.add(key)) {
                    throw duplicateDenial();
                }
            })
            .sorted(Comparator
                .comparing(EmployeePermissionDenialItem::permissionCode)
                .thenComparing(
                    EmployeePermissionDenialItem::projectId,
                    Comparator.nullsFirst(Long::compareTo)
                ))
            .toList();
    }

    private EmployeeManagementRepository.EmployeeBaseRecord requireEmployee(Long userId) {
        return employees.findEmployeeBase(userId)
            .orElseThrow(() -> new BusinessException(
                "CORE_USER_NOT_FOUND",
                "员工账号不存在",
                HttpStatus.NOT_FOUND
            ));
    }

    private static String normalizeCode(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeReason(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty()) {
            throw new BusinessException(
                "CORE_AUTHORIZATION_DENIAL_REASON_REQUIRED",
                "请填写禁用原因",
                HttpStatus.BAD_REQUEST
            );
        }
        if (normalized.length() > 512) {
            throw new BusinessException(
                "CORE_AUTHORIZATION_DENIAL_REASON_INVALID",
                "禁用原因不能超过 512 个字符",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private static BusinessException duplicateDenial() {
        return new BusinessException(
            "CORE_AUTHORIZATION_DENIAL_DUPLICATED",
            "同一禁用项不能重复配置",
            HttpStatus.BAD_REQUEST
        );
    }
}
