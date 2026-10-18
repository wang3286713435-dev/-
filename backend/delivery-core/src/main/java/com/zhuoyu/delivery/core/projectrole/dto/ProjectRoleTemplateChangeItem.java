package com.zhuoyu.delivery.core.projectrole.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

public record ProjectRoleTemplateChangeItem(
    @NotBlank(message = "角色代码不能为空") String code,
    @NotBlank(message = "角色名称不能为空") String name,
    String description,
    @NotBlank(message = "角色状态不能为空") String status,
    List<@Valid ProjectRoleTemplatePermissionItem> permissions
) {
    public ProjectRoleTemplateChangeItem {
        permissions = permissions == null ? List.of() : List.copyOf(permissions);
    }
}
