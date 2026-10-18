package com.zhuoyu.delivery.core.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

public record EmployeePermissionDenialItem(
    @NotBlank(message = "请选择禁用功能")
    String permissionCode,

    @Positive(message = "禁用项目无效")
    Long projectId,

    @NotBlank(message = "请填写功能禁用原因")
    String reason
) {
}
