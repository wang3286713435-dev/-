package com.zhuoyu.delivery.core.user.application;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import com.zhuoyu.delivery.core.user.dto.EmployeeDetailResponse;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository.EmployeeBaseRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeSystemRoleAdministrationApplicationService {

    private static final Set<String> ALLOWED_ROLES = Set.of(
        SystemRoleRepository.SUPER_ADMIN,
        SystemRoleRepository.COMPANY_MANAGEMENT
    );

    private final EmployeeManagementRepository employees;
    private final EmployeeManagementApplicationService employeeManagement;
    private final SystemRoleApplicationService systemRoles;
    private final AuditLogApplicationService audit;

    public EmployeeSystemRoleAdministrationApplicationService(
        EmployeeManagementRepository employees,
        EmployeeManagementApplicationService employeeManagement,
        SystemRoleApplicationService systemRoles,
        AuditLogApplicationService audit
    ) {
        this.employees = employees;
        this.employeeManagement = employeeManagement;
        this.systemRoles = systemRoles;
        this.audit = audit;
    }

    public PreparedEmployeeSystemRoleChange prepare(
        Long operatorId,
        Long userId,
        List<String> requestedRoleCodes
    ) {
        systemRoles.requireSuperAdmin(operatorId);
        EmployeeBaseRecord employee = requireActiveEmployee(userId);
        List<String> roleCodes = normalizeRoleCodes(requestedRoleCodes);
        String digest = WebSessionSecrets.sha256Base64Url(
            AuthorizationChangeApplicationService.EMPLOYEE_SYSTEM_ROLES
                + "|" + userId + "|" + String.join(",", roleCodes)
        );
        return new PreparedEmployeeSystemRoleChange(
            userId,
            employee.authVersion(),
            roleCodes,
            digest,
            new AuthorizationChangeSummary(
                AuthorizationChangeApplicationService.EMPLOYEE_SYSTEM_ROLES,
                userId,
                employee.displayName(),
                0,
                roleCodes.size(),
                roleCodes
            )
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeDetailResponse apply(
        Long operatorId,
        PreparedEmployeeSystemRoleChange prepared,
        long expectedAuthVersion
    ) {
        Long userId = prepared.targetUserId();
        systemRoles.lockSuperAdminManagementWrite(operatorId, List.of(userId));
        EmployeeBaseRecord employee = requireActiveEmployee(userId);
        if (employee.authVersion() != expectedAuthVersion) {
            throw versionConflict();
        }
        boolean changed = systemRoles.replaceDirectSystemRolesAfterLock(
            operatorId,
            userId,
            prepared.systemRoleCodes()
        );
        if (changed) {
            systemRoles.invalidateAuthorizationSessions(
                userId,
                operatorId,
                "SYSTEM_ROLE_CHANGED"
            );
        }
        audit.record(
            null,
            "core.user.system_roles.update",
            "USER",
            String.valueOf(userId),
            operatorId,
            Map.of(
                "systemRoleCodes", prepared.systemRoleCodes(),
                "changed", changed
            )
        );
        return employeeManagement.getEmployee(operatorId, userId);
    }

    private EmployeeBaseRecord requireActiveEmployee(Long userId) {
        EmployeeBaseRecord employee = employees.findEmployeeBase(userId)
            .orElseThrow(() -> new BusinessException(
                "CORE_USER_NOT_FOUND",
                "员工账号不存在",
                HttpStatus.NOT_FOUND
            ));
        if (!"ACTIVE".equals(employee.status())) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_TARGET_INVALID",
                "系统角色只能授予启用中的公司员工",
                HttpStatus.BAD_REQUEST
            );
        }
        return employee;
    }

    private static List<String> normalizeRoleCodes(List<String> requested) {
        List<String> normalized = requested == null
            ? List.of()
            : requested.stream()
                .filter(java.util.Objects::nonNull)
                .map(value -> value.trim().toUpperCase(Locale.ROOT))
                .filter(value -> !value.isBlank())
                .distinct()
                .sorted()
                .toList();
        if (!ALLOWED_ROLES.containsAll(normalized)) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_INVALID",
                "当前系统角色不受支持",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private static BusinessException versionConflict() {
        return new BusinessException(
            "CORE_AUTHORIZATION_VERSION_CONFLICT",
            "员工权限已被其他管理员更新，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }
}
