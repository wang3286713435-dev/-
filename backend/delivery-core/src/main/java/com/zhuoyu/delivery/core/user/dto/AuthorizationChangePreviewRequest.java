package com.zhuoyu.delivery.core.user.dto;

import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateChangeItem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.List;

public record AuthorizationChangePreviewRequest(
    @NotBlank(message = "请选择授权变更类型") String changeType,
    @Positive(message = "目标员工无效") Long targetUserId,
    List<@Valid EmployeeProjectRoleItem> assignments,
    List<@Valid EmployeeProjectDenialItem> projectDenials,
    List<@Valid EmployeePermissionDenialItem> permissionDenials,
    @Positive(message = "目标部门无效") Long targetOrganizationUnitId,
    Boolean managementEnabled,
    List<String> systemRoleCodes,
    @Valid ProjectRoleTemplateChangeItem roleTemplate
) {
    public AuthorizationChangePreviewRequest(
        String changeType,
        Long targetUserId,
        List<EmployeeProjectRoleItem> assignments
    ) {
        this(changeType, targetUserId, assignments, List.of(), List.of(), null, null, List.of(), null);
    }

    public AuthorizationChangePreviewRequest(
        String changeType,
        Long targetUserId,
        List<EmployeeProjectRoleItem> assignments,
        List<EmployeeProjectDenialItem> projectDenials,
        List<EmployeePermissionDenialItem> permissionDenials
    ) {
        this(
            changeType,
            targetUserId,
            assignments,
            projectDenials,
            permissionDenials,
            null,
            null,
            List.of(),
            null
        );
    }

    public AuthorizationChangePreviewRequest(
        String changeType,
        Long targetUserId,
        List<EmployeeProjectRoleItem> assignments,
        List<EmployeeProjectDenialItem> projectDenials,
        List<EmployeePermissionDenialItem> permissionDenials,
        Long targetOrganizationUnitId,
        Boolean managementEnabled
    ) {
        this(
            changeType,
            targetUserId,
            assignments,
            projectDenials,
            permissionDenials,
            targetOrganizationUnitId,
            managementEnabled,
            List.of(),
            null
        );
    }

    public AuthorizationChangePreviewRequest(
        String changeType,
        Long targetUserId,
        List<EmployeeProjectRoleItem> assignments,
        List<EmployeeProjectDenialItem> projectDenials,
        List<EmployeePermissionDenialItem> permissionDenials,
        Long targetOrganizationUnitId,
        Boolean managementEnabled,
        List<String> systemRoleCodes
    ) {
        this(
            changeType,
            targetUserId,
            assignments,
            projectDenials,
            permissionDenials,
            targetOrganizationUnitId,
            managementEnabled,
            systemRoleCodes,
            null
        );
    }

    public AuthorizationChangePreviewRequest {
        assignments = assignments == null ? List.of() : List.copyOf(assignments);
        projectDenials = projectDenials == null ? List.of() : List.copyOf(projectDenials);
        permissionDenials = permissionDenials == null ? List.of() : List.copyOf(permissionDenials);
        systemRoleCodes = systemRoleCodes == null ? List.of() : List.copyOf(systemRoleCodes);
    }
}
