package com.zhuoyu.delivery.core.user.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record AuthorizationChangeCommitRequest(
    @NotBlank(message = "授权变更确认已失效，请重新预览") String changeToken,
    @NotNull(message = "授权变更内容不能为空") @Valid AuthorizationChangePreviewRequest change
) {
}
