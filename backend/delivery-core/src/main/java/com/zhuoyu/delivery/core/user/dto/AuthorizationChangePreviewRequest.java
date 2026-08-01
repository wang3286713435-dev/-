package com.zhuoyu.delivery.core.user.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.List;

public record AuthorizationChangePreviewRequest(
    @NotBlank(message = "请选择授权变更类型") String changeType,
    @NotNull(message = "请选择目标员工") @Positive(message = "目标员工无效") Long targetUserId,
    List<@Valid EmployeeProjectRoleItem> assignments
) {
}
