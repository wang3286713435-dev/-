package com.zhuoyu.delivery.core.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record EmployeeProjectDenialItem(
    @NotNull(message = "请选择禁用项目")
    @Positive(message = "禁用项目无效")
    Long projectId,

    @NotBlank(message = "请填写项目禁用原因")
    String reason
) {
}
