package com.zhuoyu.delivery.core.projectrole.dto;

public record ProjectPermissionResponse(
    String permissionCode,
    String name,
    String moduleCode,
    String actionCode
) {
}
