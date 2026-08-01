package com.zhuoyu.delivery.core.user.application;

import com.zhuoyu.delivery.core.rbac.application.AuthorizationChangeTokenService;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeCommitRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangePreviewRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangePreviewResponse;
import com.zhuoyu.delivery.core.organization.application.OrganizationAuthorizationApplicationService;
import com.zhuoyu.delivery.core.organization.application.PreparedOrganizationManagementChange;
import com.zhuoyu.delivery.core.projectrole.application.PreparedProjectRoleTemplateChange;
import com.zhuoyu.delivery.core.projectrole.application.ProjectRoleTemplateApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class AuthorizationChangeApplicationService {

    public static final String EMPLOYEE_PROJECT_ROLES = "EMPLOYEE_PROJECT_ROLES";
    public static final String EMPLOYEE_DENIALS = "EMPLOYEE_DENIALS";
    public static final String ORGANIZATION_MANAGEMENT = "ORGANIZATION_MANAGEMENT";
    public static final String EMPLOYEE_SYSTEM_ROLES = "EMPLOYEE_SYSTEM_ROLES";
    public static final String PROJECT_ROLE_TEMPLATE = "PROJECT_ROLE_TEMPLATE";

    private final EmployeeManagementApplicationService employees;
    private final EmployeeAuthorizationAdministrationApplicationService authorizationAdministration;
    private final OrganizationAuthorizationApplicationService organizationAuthorization;
    private final EmployeeSystemRoleAdministrationApplicationService systemRoleAdministration;
    private final ProjectRoleTemplateApplicationService roleTemplates;
    private final AuthorizationChangeTokenService tokens;

    public AuthorizationChangeApplicationService(
        EmployeeManagementApplicationService employees,
        EmployeeAuthorizationAdministrationApplicationService authorizationAdministration,
        OrganizationAuthorizationApplicationService organizationAuthorization,
        EmployeeSystemRoleAdministrationApplicationService systemRoleAdministration,
        ProjectRoleTemplateApplicationService roleTemplates,
        AuthorizationChangeTokenService tokens
    ) {
        this.employees = employees;
        this.authorizationAdministration = authorizationAdministration;
        this.organizationAuthorization = organizationAuthorization;
        this.systemRoleAdministration = systemRoleAdministration;
        this.roleTemplates = roleTemplates;
        this.tokens = tokens;
    }

    public AuthorizationChangePreviewResponse preview(
        Long operatorId,
        AuthorizationChangePreviewRequest request
    ) {
        String changeType = normalizeChangeType(request.changeType());
        PreparedChange prepared = prepare(operatorId, request, changeType);
        var token = tokens.issue(
            operatorId,
            prepared.targetId,
            changeType,
            prepared.requestDigest,
            prepared.targetAuthVersion
        );
        return new AuthorizationChangePreviewResponse(
            token.value(),
            token.expiresAt(),
            prepared.targetAuthVersion,
            prepared.summary
        );
    }

    public Object commit(
        Long operatorId,
        AuthorizationChangeCommitRequest request
    ) {
        var change = request.change();
        String changeType = normalizeChangeType(change.changeType());
        var claims = parseToken(request.changeToken());
        PreparedChange prepared = prepare(operatorId, change, changeType);
        if (!operatorId.equals(claims.operatorId())
            || !prepared.targetId.equals(claims.targetUserId())
            || !changeType.equals(claims.changeType())) {
            throw confirmationRequired();
        }
        if (!WebSessionSecrets.constantTimeEquals(
            prepared.requestDigest,
            claims.requestDigest()
        )) {
            throw confirmationRequired();
        }
        if (prepared.targetAuthVersion != claims.targetAuthVersion()) {
            throw versionConflict();
        }
        if (EMPLOYEE_PROJECT_ROLES.equals(changeType)) {
            return employees.applyPreparedProjectRoleChange(
                operatorId,
                prepared.projectRoleChange,
                claims.targetAuthVersion()
            );
        }
        if (EMPLOYEE_DENIALS.equals(changeType)) {
            return authorizationAdministration.apply(
                operatorId,
                prepared.denialChange,
                claims.targetAuthVersion()
            );
        }
        if (ORGANIZATION_MANAGEMENT.equals(changeType)) {
            return organizationAuthorization.apply(
                operatorId,
                prepared.organizationManagementChange,
                claims.targetAuthVersion()
            );
        }
        if (PROJECT_ROLE_TEMPLATE.equals(changeType)) {
            return roleTemplates.applyChange(
                operatorId,
                prepared.roleTemplateChange,
                claims.targetAuthVersion()
            );
        }
        return systemRoleAdministration.apply(
            operatorId,
            prepared.systemRoleChange,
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
        if (!EMPLOYEE_PROJECT_ROLES.equals(normalized)
            && !EMPLOYEE_DENIALS.equals(normalized)
            && !ORGANIZATION_MANAGEMENT.equals(normalized)
            && !EMPLOYEE_SYSTEM_ROLES.equals(normalized)
            && !PROJECT_ROLE_TEMPLATE.equals(normalized)) {
            throw new BusinessException(
                "CORE_AUTHORIZATION_CHANGE_TYPE_INVALID",
                "当前授权变更类型不受支持",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private PreparedChange prepare(
        Long operatorId,
        AuthorizationChangePreviewRequest request,
        String changeType
    ) {
        if (EMPLOYEE_PROJECT_ROLES.equals(changeType)) {
            requireUserTarget(request.targetUserId());
            PreparedProjectRoleChange prepared = employees.prepareProjectRoleChange(
                operatorId,
                request.targetUserId(),
                request.assignments()
            );
            return PreparedChange.projectRoles(prepared);
        }
        if (EMPLOYEE_DENIALS.equals(changeType)) {
            requireUserTarget(request.targetUserId());
            PreparedEmployeeDenialChange prepared = authorizationAdministration.prepare(
                operatorId,
                request.targetUserId(),
                request.projectDenials(),
                request.permissionDenials()
            );
            return PreparedChange.denials(prepared);
        }
        if (ORGANIZATION_MANAGEMENT.equals(changeType)) {
            PreparedOrganizationManagementChange prepared = organizationAuthorization.prepare(
                operatorId,
                request.targetOrganizationUnitId(),
                request.managementEnabled()
            );
            return PreparedChange.organizationManagement(prepared);
        }
        if (PROJECT_ROLE_TEMPLATE.equals(changeType)) {
            PreparedProjectRoleTemplateChange prepared = roleTemplates.prepareChange(
                operatorId,
                request.roleTemplate()
            );
            return PreparedChange.roleTemplate(prepared);
        }
        requireUserTarget(request.targetUserId());
        PreparedEmployeeSystemRoleChange prepared = systemRoleAdministration.prepare(
            operatorId,
            request.targetUserId(),
            request.systemRoleCodes()
        );
        return PreparedChange.systemRoles(prepared);
    }

    private static void requireUserTarget(Long targetUserId) {
        if (targetUserId == null) {
            throw new BusinessException(
                "CORE_AUTHORIZATION_CHANGE_TARGET_INVALID",
                "请选择目标员工",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private static final class PreparedChange {
        private final Long targetId;
        private final long targetAuthVersion;
        private final String requestDigest;
        private final com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary summary;
        private final PreparedProjectRoleChange projectRoleChange;
        private final PreparedEmployeeDenialChange denialChange;
        private final PreparedOrganizationManagementChange organizationManagementChange;
        private final PreparedEmployeeSystemRoleChange systemRoleChange;
        private final PreparedProjectRoleTemplateChange roleTemplateChange;

        private PreparedChange(
            Long targetId,
            long targetAuthVersion,
            String requestDigest,
            com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary summary,
            PreparedProjectRoleChange projectRoleChange,
            PreparedEmployeeDenialChange denialChange,
            PreparedOrganizationManagementChange organizationManagementChange,
            PreparedEmployeeSystemRoleChange systemRoleChange,
            PreparedProjectRoleTemplateChange roleTemplateChange
        ) {
            this.targetId = targetId;
            this.targetAuthVersion = targetAuthVersion;
            this.requestDigest = requestDigest;
            this.summary = summary;
            this.projectRoleChange = projectRoleChange;
            this.denialChange = denialChange;
            this.organizationManagementChange = organizationManagementChange;
            this.systemRoleChange = systemRoleChange;
            this.roleTemplateChange = roleTemplateChange;
        }

        private static PreparedChange projectRoles(PreparedProjectRoleChange prepared) {
            return new PreparedChange(
                prepared.targetUserId(),
                prepared.targetAuthVersion(),
                prepared.requestDigest(),
                prepared.summary(),
                prepared,
                null,
                null,
                null,
                null
            );
        }

        private static PreparedChange denials(PreparedEmployeeDenialChange prepared) {
            return new PreparedChange(
                prepared.targetUserId(),
                prepared.targetAuthVersion(),
                prepared.requestDigest(),
                prepared.summary(),
                null,
                prepared,
                null,
                null,
                null
            );
        }

        private static PreparedChange organizationManagement(
            PreparedOrganizationManagementChange prepared
        ) {
            return new PreparedChange(
                prepared.organizationUnitId(),
                prepared.targetVersion(),
                prepared.requestDigest(),
                prepared.summary(),
                null,
                null,
                prepared,
                null,
                null
            );
        }

        private static PreparedChange systemRoles(PreparedEmployeeSystemRoleChange prepared) {
            return new PreparedChange(
                prepared.targetUserId(),
                prepared.targetAuthVersion(),
                prepared.requestDigest(),
                prepared.summary(),
                null,
                null,
                null,
                prepared,
                null
            );
        }

        private static PreparedChange roleTemplate(
            PreparedProjectRoleTemplateChange prepared
        ) {
            return new PreparedChange(
                prepared.targetId(),
                prepared.targetVersion(),
                prepared.requestDigest(),
                prepared.summary(),
                null,
                null,
                null,
                null,
                prepared
            );
        }
    }
}
