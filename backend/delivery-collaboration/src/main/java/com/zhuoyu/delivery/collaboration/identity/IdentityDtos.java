package com.zhuoyu.delivery.collaboration.identity;

import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.net.URI;

public final class IdentityDtos {

    private IdentityDtos() {
    }

    public record InvitationRequest(
        @NotBlank(message = "phoneNumber 不能为空") String phoneNumber,
        @NotBlank(message = "provider 不能为空") String provider,
        @NotBlank(message = "target 不能为空") String target,
        Long jobId
    ) {
    }

    public record InvitationResponse(
        String invitationToken,
        Instant expiresAt,
        String entryPath
    ) {
    }

    public record WeChatCodeExchangeRequest(
        @NotBlank(message = "code 不能为空") String code,
        @NotBlank(message = "phoneCode 不能为空") String phoneCode,
        @NotBlank(message = "invitationToken 不能为空") String invitationToken
    ) {
    }

    public record IdentityLaunchResponse(
        String webViewLaunchId,
        Instant expiresAt
    ) {
    }

    public record WeComStartRequest(
        String invitationToken,
        Long projectId,
        String target,
        Long jobId
    ) {
    }

    public record WeComStartResult(
        URI authorizeUri,
        String state,
        Instant expiresAt
    ) {
    }

    public record WeComCallbackResult(
        String redirectUrl
    ) {
    }
}
