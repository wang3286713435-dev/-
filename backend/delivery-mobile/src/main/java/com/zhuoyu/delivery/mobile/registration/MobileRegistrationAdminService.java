package com.zhuoyu.delivery.mobile.registration;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.mobile.api.MobileDtos.ApproveEmployeeRegistrationRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.CursorPage;
import com.zhuoyu.delivery.mobile.api.MobileDtos.EmployeeRegistrationApprovalOptionsDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.EmployeeRegistrationDecisionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.EmployeeRegistrationSummaryDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.ProjectRoleAssignmentRequest;
import com.zhuoyu.delivery.mobile.api.RegistrationState;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MobileRegistrationAdminService {

    private final MobileRegistrationAdminStore store;
    private final AuditLogApplicationService audit;
    private final Clock clock;
    private final SystemRoleApplicationService systemRoles;

    public MobileRegistrationAdminService(
        MobileRegistrationAdminStore store,
        AuditLogApplicationService audit,
        Clock clock,
        SystemRoleApplicationService systemRoles
    ) {
        this.store = store;
        this.audit = audit;
        this.clock = clock;
        this.systemRoles = systemRoles;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeRegistrationDecisionDto approve(
        Long operatorId,
        Long registrationId,
        ApproveEmployeeRegistrationRequest request
    ) {
        requireAdmin(operatorId);
        systemRoles.lockSuperAdminManagementWrite(operatorId, List.of());
        var registration = requirePending(registrationId);
        List<ProjectRoleAssignmentRequest> assignments = normalizeAssignments(request.projectAssignments());
        var selection = store.validateApprovalSelections(
            request.organizationUnitId(),
            request.positionId(),
            assignments
        );
        store.lockApprovalAuthorization(assignments);
        Instant now = clock.instant();
        Long employeeId;
        try {
            employeeId = store.insertEmployee(new MobileRegistrationAdminStore.NewEmployee(
                normalizeUsername(request.username(), registration.phoneNumber()),
                registration.phoneNumber(),
                registration.passwordHash(),
                registration.realName(),
                registration.nickname(),
                request.organizationUnitId(),
                selection.organizationName(),
                request.positionId(),
                selection.positionName(),
                operatorId,
                now
            ));
            store.insertProjectAssignments(employeeId, assignments, operatorId);
            store.bindWechatIdentity(
                registration.tenantKey(),
                registration.subjectHash(),
                employeeId,
                operatorId,
                now
            );
            store.markApproved(
                registrationId,
                employeeId,
                request.organizationUnitId(),
                request.positionId(),
                operatorId,
                now
            );
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(
                "MOBILE_REGISTRATION_APPROVAL_CONFLICT",
                "用户名、手机号或微信身份已被占用",
                HttpStatus.CONFLICT
            );
        }
        audit.record(
            null,
            "mobile",
            "mobile.registration.approve",
            "EMPLOYEE_REGISTRATION",
            String.valueOf(registrationId),
            operatorId,
            Map.of(
                "employeeId", employeeId,
                "organizationUnitId", request.organizationUnitId(),
                "positionId", request.positionId(),
                "assignmentCount", assignments.size()
            )
        );
        return new EmployeeRegistrationDecisionDto(
            registrationId,
            RegistrationState.APPROVED,
            employeeId,
            null,
            now
        );
    }

    public CursorPage<EmployeeRegistrationSummaryDto> list(Long operatorId, String state, String afterCursor, int limit) {
        requireAdmin(operatorId);
        RegistrationState normalizedState;
        try {
            normalizedState = RegistrationState.valueOf(
                state == null || state.isBlank() ? "PENDING" : state.trim().toUpperCase()
            );
        } catch (IllegalArgumentException exception) {
            throw new BusinessException("MOBILE_REGISTRATION_STATE_INVALID", "注册状态无效", HttpStatus.BAD_REQUEST);
        }
        Long afterId = parseCursor(afterCursor);
        int pageSize = Math.max(1, Math.min(limit <= 0 ? 50 : limit, 100));
        List<MobileRegistrationAdminStore.ApprovalRecord> rows = store.list(normalizedState.name(), afterId, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        List<MobileRegistrationAdminStore.ApprovalRecord> pageRows = hasMore ? rows.subList(0, pageSize) : rows;
        List<EmployeeRegistrationSummaryDto> items = pageRows.stream()
            .map(row -> new EmployeeRegistrationSummaryDto(
                row.id(),
                RegistrationState.valueOf(row.state()),
                row.realName(),
                row.nickname(),
                maskPhone(row.phoneNumber()),
                row.departmentApplication(),
                row.submittedAt()
            ))
            .toList();
        String nextCursor = hasMore && !pageRows.isEmpty()
            ? String.valueOf(pageRows.getLast().id())
            : null;
        return new CursorPage<>(items, nextCursor, hasMore);
    }

    public EmployeeRegistrationApprovalOptionsDto options(Long operatorId) {
        requireAdmin(operatorId);
        return new EmployeeRegistrationApprovalOptionsDto(
            store.organizationOptions(),
            store.positionOptions(),
            store.projectOptions()
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EmployeeRegistrationDecisionDto reject(Long operatorId, Long registrationId, String reason) {
        requireAdmin(operatorId);
        systemRoles.lockSuperAdminManagementWrite(operatorId, List.of());
        requirePending(registrationId);
        String normalizedReason = reason == null ? "" : reason.trim();
        if (normalizedReason.isEmpty() || normalizedReason.length() > 500) {
            throw new BusinessException("MOBILE_REGISTRATION_REJECTION_INVALID", "请填写 1-500 字的驳回原因", HttpStatus.BAD_REQUEST);
        }
        Instant now = clock.instant();
        store.markRejected(registrationId, normalizedReason, operatorId, now);
        audit.record(
            null,
            "mobile",
            "mobile.registration.reject",
            "EMPLOYEE_REGISTRATION",
            String.valueOf(registrationId),
            operatorId,
            Map.of("reasonLength", normalizedReason.length())
        );
        return new EmployeeRegistrationDecisionDto(
            registrationId,
            RegistrationState.REJECTED,
            null,
            normalizedReason,
            now
        );
    }

    private MobileRegistrationAdminStore.ApprovalRecord requirePending(Long registrationId) {
        var registration = store.findForUpdate(registrationId)
            .orElseThrow(() -> new BusinessException(
                "MOBILE_REGISTRATION_NOT_FOUND",
                "员工注册申请不存在",
                HttpStatus.NOT_FOUND
            ));
        if (!"PENDING".equals(registration.state())) {
            throw new BusinessException(
                "MOBILE_REGISTRATION_ALREADY_DECIDED",
                "员工注册申请已完成处理",
                HttpStatus.CONFLICT
            );
        }
        return registration;
    }

    private void requireAdmin(Long operatorId) {
        if (!systemRoles.isSuperAdmin(operatorId)) {
            throw new BusinessException(
                "CORE_USER_MANAGE_FORBIDDEN",
                "仅超级管理员可审批员工注册",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private List<ProjectRoleAssignmentRequest> normalizeAssignments(List<ProjectRoleAssignmentRequest> assignments) {
        List<ProjectRoleAssignmentRequest> normalized = assignments == null ? List.of() : List.copyOf(assignments);
        Set<Long> projects = new HashSet<>();
        for (ProjectRoleAssignmentRequest assignment : normalized) {
            if (assignment == null || assignment.projectId() == null || assignment.roleId() == null) {
                throw new BusinessException("MOBILE_REGISTRATION_ASSIGNMENT_INVALID", "项目和角色不能为空", HttpStatus.BAD_REQUEST);
            }
            if (!projects.add(assignment.projectId())) {
                throw new BusinessException("MOBILE_REGISTRATION_ASSIGNMENT_DUPLICATED", "同一项目只能分配一个角色", HttpStatus.BAD_REQUEST);
            }
        }
        return normalized;
    }

    private String normalizeUsername(String requested, String phoneNumber) {
        if (requested == null || requested.isBlank()) {
            return phoneNumber;
        }
        String username = requested.trim();
        if (!username.matches("^[A-Za-z][A-Za-z0-9._-]{2,31}$")) {
            throw new BusinessException(
                "CORE_AUTH_USERNAME_INVALID",
                "用户名需以字母开头，长度 3-32 位",
                HttpStatus.BAD_REQUEST
            );
        }
        return username;
    }

    private Long parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            long value = Long.parseLong(cursor.trim());
            if (value <= 0) throw new NumberFormatException("non-positive cursor");
            return value;
        } catch (NumberFormatException exception) {
            throw new BusinessException("MOBILE_REGISTRATION_CURSOR_INVALID", "分页游标无效", HttpStatus.BAD_REQUEST);
        }
    }

    private String maskPhone(String phoneNumber) {
        if (phoneNumber == null || phoneNumber.length() < 7) {
            return "***";
        }
        return phoneNumber.substring(0, 3) + "****" + phoneNumber.substring(phoneNumber.length() - 4);
    }
}
