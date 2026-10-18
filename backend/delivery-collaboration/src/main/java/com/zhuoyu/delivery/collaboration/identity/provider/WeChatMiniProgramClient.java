package com.zhuoyu.delivery.collaboration.identity.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class WeChatMiniProgramClient {

    private static final String CODE_EXCHANGE_URL = "https://api.weixin.qq.com/sns/jscode2session";
    private static final String ACCESS_TOKEN_URL = "https://api.weixin.qq.com/cgi-bin/token";
    private static final String PHONE_URL = "https://api.weixin.qq.com/wxa/business/getuserphonenumber";
    private static final String SUBSCRIPTION_URL =
        "https://api.weixin.qq.com/cgi-bin/message/subscribe/send";
    private final TencentHttpTransport transport;
    private final CollaborationIdentityProperties properties;
    private final Clock clock;
    private volatile CachedToken cachedToken;

    public WeChatMiniProgramClient(TencentHttpTransport transport, CollaborationIdentityProperties properties) {
        this(transport, properties, Clock.systemUTC());
    }

    @Autowired
    public WeChatMiniProgramClient(
        TencentHttpTransport transport,
        CollaborationIdentityProperties properties,
        Clock clock
    ) {
        this.transport = transport;
        this.properties = properties;
        this.clock = clock;
    }

    public WeChatIdentity exchangeCode(String code) {
        String appId = requireConfigured(properties.getWechat().getAppId());
        String appSecret = requireConfigured(properties.getWechat().getAppSecret());
        if (code == null || code.isBlank() || code.length() > 512) {
            throw new BusinessException("COLLABORATION_WECHAT_CODE_INVALID", "微信登录凭证无效", HttpStatus.UNAUTHORIZED);
        }
        URI uri = UriComponentsBuilder.fromUriString(CODE_EXCHANGE_URL)
            .queryParam("appid", appId)
            .queryParam("secret", appSecret)
            .queryParam("js_code", code)
            .queryParam("grant_type", "authorization_code")
            .build()
            .encode()
            .toUri();
        JsonNode payload = transport.get(uri);
        if (payload == null || payload.path("errcode").asInt(0) != 0 || payload.path("openid").asText("").isBlank()) {
            throw new BusinessException("COLLABORATION_WECHAT_IDENTITY_REJECTED", "微信身份验证未通过", HttpStatus.UNAUTHORIZED);
        }
        return new WeChatIdentity(payload.path("openid").asText());
    }

    public WeChatPhone exchangePhoneCode(String phoneCode) {
        if (phoneCode == null || phoneCode.isBlank() || phoneCode.length() > 512) {
            throw phoneRejected();
        }
        String accessToken = accessToken();
        URI uri = UriComponentsBuilder.fromUriString(PHONE_URL)
            .queryParam("access_token", accessToken)
            .build().encode().toUri();
        JsonNode requestBody = JsonNodeFactory.instance.objectNode().put("code", phoneCode);
        JsonNode payload = transport.post(uri, requestBody);
        JsonNode phoneInfo = payload == null ? null : payload.path("phone_info");
        String purePhone = phoneInfo == null ? "" : phoneInfo.path("purePhoneNumber").asText("");
        String countryCode = phoneInfo == null ? "" : phoneInfo.path("countryCode").asText("");
        if (!successful(payload) || purePhone.isBlank() || countryCode.isBlank()) {
            throw phoneRejected();
        }
        return new WeChatPhone(purePhone, countryCode);
    }

    public SubscriptionDeliveryResult sendSubscriptionMessage(SubscriptionMessage message) {
        if (message == null
            || isBlank(message.openId())
            || isBlank(message.templateId())
            || message.data() == null
            || message.data().isEmpty()) {
            throw new IllegalArgumentException("Subscription message is incomplete");
        }
        String accessToken = accessToken();
        URI uri = UriComponentsBuilder.fromUriString(SUBSCRIPTION_URL)
            .queryParam("access_token", accessToken)
            .build().encode().toUri();
        var data = JsonNodeFactory.instance.objectNode();
        message.data().forEach((key, value) ->
            data.set(key, JsonNodeFactory.instance.objectNode().put("value", value))
        );
        var request = JsonNodeFactory.instance.objectNode()
            .put("touser", message.openId())
            .put("template_id", message.templateId())
            .put("page", message.page())
            .put("miniprogram_state", message.miniProgramState())
            .put("lang", message.language())
            .set("data", data);
        JsonNode payload = transport.post(uri, request);
        int errorCode = payload == null ? -1 : payload.path("errcode").asInt(-1);
        return new SubscriptionDeliveryResult(errorCode == 0, errorCode);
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
            String appId = requireConfigured(properties.getWechat().getAppId());
            String appSecret = requireConfigured(properties.getWechat().getAppSecret());
            JsonNode payload = transport.get(UriComponentsBuilder.fromUriString(ACCESS_TOKEN_URL)
                .queryParam("grant_type", "client_credential")
                .queryParam("appid", appId)
                .queryParam("secret", appSecret)
                .build().encode().toUri());
            String token = payload == null ? "" : payload.path("access_token").asText("");
            if (!successful(payload) || token.isBlank()) {
                throw new BusinessException(
                    "COLLABORATION_WECHAT_PROVIDER_REJECTED",
                    "微信身份服务拒绝了请求",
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

    private BusinessException phoneRejected() {
        return new BusinessException(
            "COLLABORATION_WECHAT_PHONE_REJECTED",
            "微信手机号验证未通过",
            HttpStatus.UNAUTHORIZED
        );
    }

    private String requireConfigured(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(
                "COLLABORATION_WECHAT_NOT_CONFIGURED",
                "微信小程序身份服务尚未配置",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        return value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record WeChatIdentity(String openId) {
    }

    public record WeChatPhone(String purePhoneNumber, String countryCode) {
    }

    public record SubscriptionMessage(
        String openId,
        String templateId,
        String page,
        String miniProgramState,
        String language,
        Map<String, String> data,
        Instant occurredAt
    ) {
        public SubscriptionMessage {
            data = data == null ? Map.of() : Map.copyOf(data);
        }

        @Override
        public String toString() {
            return "SubscriptionMessage[redacted]";
        }
    }

    public record SubscriptionDeliveryResult(boolean success, int errorCode) {
    }

    private record CachedToken(String value, Instant expiresAt) {
    }
}
