package com.zhuoyu.delivery.collaboration.webauth;

import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.time.Instant;

public final class CollaborationWebAuthDtos {

    private CollaborationWebAuthDtos() {
    }

    public record PasswordLoginRequest(
        @NotBlank(message = "请输入账号或手机号") String loginName,
        @NotBlank(message = "请输入密码") String password
    ) {
    }

    public record CollaborationLoginSession(
        Long userId,
        String displayName,
        UserAccountType accountType,
        Instant expiresAt
    ) {
    }

    /**
     * Internal hand-off from the service to the HTTP adapter. The raw token is
     * deliberately separate from the JSON response record so it can only be
     * placed in an HttpOnly cookie.
     */
    public record IssuedLobbySession(
        String rawToken,
        CollaborationLoginSession session,
        Duration maxAge
    ) {
    }

    public record LobbyUser(Long userId, UserAccountType accountType) {
    }
}
