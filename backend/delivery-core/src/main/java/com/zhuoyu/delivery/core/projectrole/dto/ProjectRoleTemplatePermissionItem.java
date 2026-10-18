package com.zhuoyu.delivery.core.projectrole.dto;

import jakarta.validation.constraints.NotBlank;

public record ProjectRoleTemplatePermissionItem(
    @NotBlank(message = "请选择角色权限") String permissionCode,
    @NotBlank(message = "请选择数据范围") String dataScope
) {
}
