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
        Instant expiresAt,
        String csrfToken,
        Instant csrfExpiresAt
    ) {
        public CollaborationLoginSession(
            Long userId,
            String displayName,
            UserAccountType accountType,
            Instant expiresAt
        ) {
            this(userId, displayName, accountType, expiresAt, null, null);
        }
    }

    public record CsrfTokenResponse(
        String csrfToken,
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

    public record LaunchExchangeSession(
        Long projectId,
        String projectName,
        String roleCode,
        String roleName,
        String targetPath,
        Instant expiresAt,
        String csrfToken,
        Instant csrfExpiresAt
    ) {
    }

    /**
     * Internal HTTP hand-off for a launch exchange. The raw lobby token is
     * deliberately kept outside the JSON response DTO and can only become an
     * HttpOnly cookie in the controller.
     */
    public record IssuedLaunchExchange(
        String rawToken,
        LaunchExchangeSession session,
        Duration maxAge
    ) {
    }

    public record LobbyUser(
        Long userId,
        UserAccountType accountType,
        String webSessionId,
        Long accountAuthVersion,
        Instant expiresAt
    ) {
        public LobbyUser(Long userId, UserAccountType accountType) {
            this(userId, accountType, null, null, null);
        }
    }
}
