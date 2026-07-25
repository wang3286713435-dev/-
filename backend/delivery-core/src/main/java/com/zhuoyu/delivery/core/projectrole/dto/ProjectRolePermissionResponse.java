package com.zhuoyu.delivery.core.projectrole.dto;

public record ProjectRolePermissionResponse(
    String permissionCode,
    String name,
    String moduleCode,
    String actionCode,
    String dataScope
) {
}
