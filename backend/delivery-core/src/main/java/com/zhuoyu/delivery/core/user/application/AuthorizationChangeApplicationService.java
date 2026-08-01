package com.zhuoyu.delivery.core.user.application;

import com.zhuoyu.delivery.core.rbac.application.AuthorizationChangeTokenService;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeCommitRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangePreviewRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangePreviewResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeeDetailResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class AuthorizationChangeApplicationService {

    public static final String EMPLOYEE_PROJECT_ROLES = "EMPLOYEE_PROJECT_ROLES";

    private final EmployeeManagementApplicationService employees;
    private final AuthorizationChangeTokenService tokens;

    public AuthorizationChangeApplicationService(
        EmployeeManagementApplicationService employees,
        AuthorizationChangeTokenService tokens
    ) {
        this.employees = employees;
        this.tokens = tokens;
    }

    public AuthorizationChangePreviewResponse preview(
        Long operatorId,
        AuthorizationChangePreviewRequest request
    ) {
        String changeType = normalizeChangeType(request.changeType());
        PreparedProjectRoleChange prepared = employees.prepareProjectRoleChange(
            operatorId,
            request.targetUserId(),
            request.assignments()
        );
        var token = tokens.issue(
            operatorId,
            prepared.targetUserId(),
            changeType,
            prepared.requestDigest(),
            prepared.targetAuthVersion()
        );
        return new AuthorizationChangePreviewResponse(
            token.value(),
            token.expiresAt(),
            prepared.targetAuthVersion(),
            prepared.summary()
        );
    }

    public EmployeeDetailResponse commit(
        Long operatorId,
        AuthorizationChangeCommitRequest request
    ) {
        var change = request.change();
        String changeType = normalizeChangeType(change.changeType());
        var claims = parseToken(request.changeToken());
        if (!operatorId.equals(claims.operatorId())
            || !change.targetUserId().equals(claims.targetUserId())
            || !changeType.equals(claims.changeType())) {
            throw confirmationRequired();
        }
        PreparedProjectRoleChange prepared = employees.prepareProjectRoleChange(
            operatorId,
            change.targetUserId(),
            change.assignments()
        );
        if (!WebSessionSecrets.constantTimeEquals(
            prepared.requestDigest(),
            claims.requestDigest()
        )) {
            throw confirmationRequired();
        }
        if (prepared.targetAuthVersion() != claims.targetAuthVersion()) {
            throw versionConflict();
        }
        return employees.applyPreparedProjectRoleChange(
            operatorId,
            prepared,
            claims.targetAuthVersion()
        );
    }

    private com.zhuoyu.delivery.core.rbac.application.AuthorizationChangeTokenClaims parseToken(
        String token
    ) {
        try {
            return tokens.parse(token);
        } catch (RuntimeException exception) {
            throw confirmationRequired();
        }
    }

    private static BusinessException confirmationRequired() {
        return new BusinessException(
            "CORE_AUTHORIZATION_CONFIRMATION_REQUIRED",
            "授权变更确认已失效，请重新预览",
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException versionConflict() {
        return new BusinessException(
            "CORE_AUTHORIZATION_VERSION_CONFLICT",
            "员工权限已被其他操作更新，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }

    private static String normalizeChangeType(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!EMPLOYEE_PROJECT_ROLES.equals(normalized)) {
            throw new BusinessException(
                "CORE_AUTHORIZATION_CHANGE_TYPE_INVALID",
                "当前授权变更类型不受支持",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }
}
