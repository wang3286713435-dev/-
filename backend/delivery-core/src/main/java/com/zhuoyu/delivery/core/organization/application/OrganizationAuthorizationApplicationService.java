package com.zhuoyu.delivery.core.organization.application;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.organization.dto.OrganizationUnitAuthorizationResponse;
import com.zhuoyu.delivery.core.organization.repository.OrganizationAuthorizationRepository;
import com.zhuoyu.delivery.core.organization.repository.OrganizationAuthorizationRepository.OrganizationUnitRecord;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.application.AuthorizationChangeApplicationService;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrganizationAuthorizationApplicationService {

    private final OrganizationAuthorizationRepository repository;
    private final SystemRoleApplicationService systemRoles;
    private final AuditLogApplicationService audit;

    public OrganizationAuthorizationApplicationService(
        OrganizationAuthorizationRepository repository,
        SystemRoleApplicationService systemRoles,
        AuditLogApplicationService audit
    ) {
        this.repository = repository;
        this.systemRoles = systemRoles;
        this.audit = audit;
    }

    public List<OrganizationUnitAuthorizationResponse> list(Long operatorId) {
        systemRoles.requireManagement(operatorId);
        return repository.findAllOrganizationUnits().stream().map(this::toResponse).toList();
    }

    public PreparedOrganizationManagementChange prepare(
        Long operatorId,
        Long organizationUnitId,
        Boolean managementEnabled
    ) {
        systemRoles.requireSuperAdmin(operatorId);
        if (organizationUnitId == null || managementEnabled == null) {
            throw invalidRequest();
        }
        OrganizationUnitRecord organization = requireOrganization(organizationUnitId);
        if (managementEnabled && !"ACTIVE".equals(organization.status())) {
            throw new BusinessException(
                "CORE_ORGANIZATION_UNIT_DISABLED",
                "停用部门不能设为管理部门",
                HttpStatus.CONFLICT
            );
        }
        List<Long> affectedUserIds = repository.findDirectActiveMemberUserIds(
            organizationUnitId
        );
        String digest = WebSessionSecrets.sha256Base64Url(
            AuthorizationChangeApplicationService.ORGANIZATION_MANAGEMENT
                + "|" + organizationUnitId
                + "|" + managementEnabled
                + "|" + organization.rowVersion()
        );
        return new PreparedOrganizationManagementChange(
            organizationUnitId,
            organization.rowVersion(),
            managementEnabled,
            affectedUserIds,
            digest,
            new AuthorizationChangeSummary(
                AuthorizationChangeApplicationService.ORGANIZATION_MANAGEMENT,
                null,
                organization.name(),
                0,
                1,
                List.of("COMPANY_MANAGEMENT"),
                "ORGANIZATION_UNIT",
                organizationUnitId,
                affectedUserIds.size(),
                managementEnabled
            )
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrganizationUnitAuthorizationResponse apply(
        Long operatorId,
        PreparedOrganizationManagementChange prepared,
        long expectedVersion
    ) {
        OrganizationUnitRecord locked = repository.lockOrganizationUnit(
            prepared.organizationUnitId()
        ).orElseThrow(OrganizationAuthorizationApplicationService::notFound);
        if (locked.rowVersion() != expectedVersion) {
            throw versionConflict();
        }
        List<Long> currentMembers = repository.findDirectActiveMemberUserIds(
            prepared.organizationUnitId()
        );
        List<Long> affectedUsers = Stream.concat(
                prepared.affectedUserIds().stream(),
                currentMembers.stream()
            )
            .distinct()
            .sorted()
            .toList();
        systemRoles.lockSuperAdminManagementWrite(operatorId, affectedUsers);
        OrganizationUnitRecord rechecked = requireOrganization(prepared.organizationUnitId());
        if (rechecked.rowVersion() != expectedVersion) {
            throw versionConflict();
        }
        if (rechecked.managementDepartment() == prepared.managementEnabled()) {
            return toResponse(rechecked);
        }
        if (!repository.setCompanyManagementRole(
            prepared.organizationUnitId(),
            prepared.managementEnabled(),
            expectedVersion,
            operatorId
        )) {
            throw versionConflict();
        }
        for (Long userId : affectedUsers) {
            systemRoles.invalidateAuthorizationSessions(
                userId,
                operatorId,
                "ORGANIZATION_MANAGEMENT_ROLE_CHANGED"
            );
        }
        audit.record(
            null,
            "core.organization.management_role.update",
            "ORGANIZATION_UNIT",
            String.valueOf(prepared.organizationUnitId()),
            operatorId,
            Map.of(
                "managementEnabled", prepared.managementEnabled(),
                "affectedUserCount", affectedUsers.size(),
                "previousRowVersion", expectedVersion
            )
        );
        return toResponse(requireOrganization(prepared.organizationUnitId()));
    }

    private OrganizationUnitRecord requireOrganization(Long organizationUnitId) {
        return repository.findOrganizationUnit(organizationUnitId)
            .orElseThrow(OrganizationAuthorizationApplicationService::notFound);
    }

    private OrganizationUnitAuthorizationResponse toResponse(OrganizationUnitRecord record) {
        return new OrganizationUnitAuthorizationResponse(
            record.organizationUnitId(),
            record.code(),
            record.name(),
            record.status(),
            record.activeMemberCount(),
            record.managementDepartment(),
            record.rowVersion()
        );
    }

    private static BusinessException invalidRequest() {
        return new BusinessException(
            "CORE_AUTHORIZATION_CHANGE_TARGET_INVALID",
            "请选择要修改的部门和管理状态",
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "CORE_ORGANIZATION_UNIT_NOT_FOUND",
            "组织部门不存在",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException versionConflict() {
        return new BusinessException(
            "CORE_AUTHORIZATION_VERSION_CONFLICT",
            "部门权限已被其他管理员更新，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }
}
