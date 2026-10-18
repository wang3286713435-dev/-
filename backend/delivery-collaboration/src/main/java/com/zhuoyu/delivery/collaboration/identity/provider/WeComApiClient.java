package com.zhuoyu.delivery.collaboration.identity.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class WeComApiClient {

    private static final String AUTHORIZE_URL = "https://open.weixin.qq.com/connect/oauth2/authorize";
    private static final String TOKEN_URL = "https://qyapi.weixin.qq.com/cgi-bin/gettoken";
    private static final String USER_INFO_URL = "https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo";
    private static final String USER_URL = "https://qyapi.weixin.qq.com/cgi-bin/user/get";
    private final TencentHttpTransport transport;
    private final CollaborationIdentityProperties properties;
    private final Clock clock;
    private volatile CachedToken cachedToken;

    public WeComApiClient(
        TencentHttpTransport transport,
        CollaborationIdentityProperties properties,
        Clock clock
    ) {
        this.transport = transport;
        this.properties = properties;
        this.clock = clock;
    }

    public URI authorizeUri(String state) {
        if (state == null || !state.matches("[A-Za-z0-9]{1,128}")) {
            throw new BusinessException("COLLABORATION_WECOM_STATE_INVALID", "企业微信登录状态无效", HttpStatus.BAD_REQUEST);
        }
        requireConfigured(properties.getWecom().getAppSecret());
        return UriComponentsBuilder.fromUriString(AUTHORIZE_URL)
            .queryParam("appid", requireConfigured(properties.getWecom().getCorpId()))
            .queryParam(
                "redirect_uri",
                URLEncoder.encode(
                    requireConfigured(properties.getWecom().getCallbackUrl()),
                    StandardCharsets.UTF_8
                )
            )
            .queryParam("response_type", "code")
            .queryParam("scope", "snsapi_base")
            .queryParam("state", state)
            .queryParam("agentid", requireConfigured(properties.getWecom().getAgentId()))
            .fragment("wechat_redirect")
            .build(true)
            .toUri();
    }

    public WeComIdentity exchangeCode(String code) {
        if (code == null || code.isBlank() || code.length() > 512) {
            throw new BusinessException("COLLABORATION_WECOM_CODE_INVALID", "企业微信登录凭证无效", HttpStatus.UNAUTHORIZED);
        }
        String accessToken = accessToken();
        JsonNode authPayload = transport.get(UriComponentsBuilder.fromUriString(USER_INFO_URL)
            .queryParam("access_token", accessToken)
            .queryParam("code", code)
            .build().encode().toUri());
        if (!successful(authPayload)) {
            throw identityRejected();
        }
        String userId = authPayload.path("userid").asText("");
        if (userId.isBlank()) {
            throw new BusinessException(
                "COLLABORATION_WECOM_MEMBER_REQUIRED",
                "仅支持已加入企业微信的项目成员",
                HttpStatus.FORBIDDEN
            );
        }
        JsonNode userPayload = transport.get(UriComponentsBuilder.fromUriString(USER_URL)
            .queryParam("access_token", accessToken)
            .queryParam("userid", userId)
            .build().encode().toUri());
        if (!successful(userPayload)) {
            // Some WeCom contact scopes intentionally omit profile fields. The stable UserID
            // is still usable for an existing binding or a one-time invitation fallback.
            return new WeComIdentity(userId, null, null);
        }
        String returnedUserId = userPayload.path("userid").asText(userId);
        String mobile = userPayload.path("mobile").asText(null);
        Integer status = userPayload.has("status") ? userPayload.path("status").asInt() : null;
        return new WeComIdentity(returnedUserId, blankToNull(mobile), status);
    }

    private String accessToken() {
        Instant now = clock.instant();
        CachedToken current = cachedToken;
        if (current != null && current.expiresAt().isAfter(now)) {
            return current.value();
        }
        synchronized (this) {
            now = clock.instant();
            current = cachedToken;
            if (current != null && current.expiresAt().isAfter(now)) {
                return current.value();
            }
            String corpId = requireConfigured(properties.getWecom().getCorpId());
            String appSecret = requireConfigured(properties.getWecom().getAppSecret());
            JsonNode payload = transport.get(UriComponentsBuilder.fromUriString(TOKEN_URL)
                .queryParam("corpid", corpId)
                .queryParam("corpsecret", appSecret)
                .build().encode().toUri());
            String token = payload == null ? "" : payload.path("access_token").asText("");
            if (!successful(payload) || token.isBlank()) {
                throw new BusinessException(
                    "COLLABORATION_WECOM_PROVIDER_REJECTED",
                    "企业微信身份服务拒绝了请求",
                    HttpStatus.BAD_GATEWAY
                );
            }
            long expiresIn = Math.max(1, payload.path("expires_in").asLong(7200) - 120);
            cachedToken = new CachedToken(token, now.plusSeconds(expiresIn));
            return token;
        }
    }

    private boolean successful(JsonNode payload) {
        return payload != null && payload.path("errcode").asInt(0) == 0;
    }

    private BusinessException identityRejected() {
        return new BusinessException(
            "COLLABORATION_WECOM_IDENTITY_REJECTED",
            "企业微信身份验证未通过",
            HttpStatus.UNAUTHORIZED
        );
    }

    private String requireConfigured(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(
                "COLLABORATION_WECOM_NOT_CONFIGURED",
                "企业微信身份服务尚未配置",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        return value;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private record CachedToken(String value, Instant expiresAt) {
    }

    public record WeComIdentity(String userId, String mobile, Integer status) {
    }
}
