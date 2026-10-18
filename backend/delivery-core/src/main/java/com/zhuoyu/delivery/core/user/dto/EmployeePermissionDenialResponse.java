package com.zhuoyu.delivery.core.user.dto;

public record EmployeePermissionDenialResponse(
    String permissionCode,
    String permissionName,
    String moduleKey,
    Long projectId,
    String projectCode,
    String projectName,
    String reason
) {
}
