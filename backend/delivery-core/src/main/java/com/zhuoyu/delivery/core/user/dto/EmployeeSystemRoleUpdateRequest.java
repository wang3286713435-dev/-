package com.zhuoyu.delivery.core.user.dto;

import jakarta.validation.constraints.NotNull;

public record EmployeeSystemRoleUpdateRequest(
    @NotNull(message = "请选择超级管理员状态") Boolean superAdmin,
    boolean confirmed
) {
}
