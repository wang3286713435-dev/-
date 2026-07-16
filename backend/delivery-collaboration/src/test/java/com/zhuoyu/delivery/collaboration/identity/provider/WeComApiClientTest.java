package com.zhuoyu.delivery.collaboration.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

class WeComApiClientTest {

    @Test
    void buildsOfficialSilentOauthUrlWithExactCallbackAndAlphaNumericState() {
        var properties = properties();
        TencentHttpTransport unused = uri -> new ObjectMapper().createObjectNode();
        WeComApiClient client = new WeComApiClient(
            unused,
            properties,
            Clock.fixed(Instant.parse("2026-07-13T06:00:00Z"), ZoneOffset.UTC)
        );

        var uri = client.authorizeUri("State1234567890");

        assertThat(uri.getScheme()).isEqualTo("https");
        assertThat(uri.getHost()).isEqualTo("open.weixin.qq.com");
        assertThat(uri.getPath()).isEqualTo("/connect/oauth2/authorize");
        assertThat(uri.getRawQuery())
            .contains("appid=corp-id")
            .contains("redirect_uri=https%3A%2F%2Fcollab.zhuoyusmart.top%2Fapi%2Fcollaboration%2Fauth%2Fwecom%2Fcallback")
            .contains("response_type=code")
            .contains("scope=snsapi_base")
            .contains("state=State1234567890")
            .contains("agentid=1000007");
        assertThat(uri.getFragment()).isEqualTo("wechat_redirect");
    }

    @Test
    void exchangesOneUseCodeForMemberAndCachesBackendAccessToken() {
        var properties = properties();
        ObjectMapper objectMapper = new ObjectMapper();
        List<URI> requested = new ArrayList<>();
        TencentHttpTransport transport = uri -> {
            requested.add(uri);
            if (uri.getPath().endsWith("/gettoken")) {
                return objectMapper.createObjectNode()
                    .put("errcode", 0).put("access_token", "server-token").put("expires_in", 7200);
            }
            if (uri.getPath().endsWith("/auth/getuserinfo")) {
                return objectMapper.createObjectNode().put("errcode", 0).put("userid", "zhangsan");
            }
            return objectMapper.createObjectNode()
                .put("errcode", 0).put("userid", "zhangsan").put("mobile", "13800138000").put("status", 1);
        };
        WeComApiClient client = new WeComApiClient(
            transport,
            properties,
            Clock.fixed(Instant.parse("2026-07-13T06:00:00Z"), ZoneOffset.UTC)
        );

        assertThat(client.exchangeCode("one-use-code"))
            .isEqualTo(new WeComApiClient.WeComIdentity("zhangsan", "13800138000", 1));
        assertThat(client.exchangeCode("another-code").userId()).isEqualTo("zhangsan");

        assertThat(requested.stream().filter(uri -> uri.getPath().endsWith("/gettoken"))).hasSize(1);
        assertThat(requested.get(0).getRawQuery()).contains("corpid=corp-id", "corpsecret=private-secret");
        assertThat(requested.get(1).getRawQuery()).contains("access_token=server-token", "code=one-use-code");
        assertThat(requested.get(2).getRawQuery()).contains("access_token=server-token", "userid=zhangsan");
    }

    @Test
    void oauthStartFailsClosedWithControlled503WhenBackendSecretIsMissing() {
        var properties = properties();
        properties.getWecom().setAppSecret("");
        WeComApiClient client = new WeComApiClient(
            uri -> new ObjectMapper().createObjectNode(),
            properties,
            Clock.fixed(Instant.parse("2026-07-13T06:00:00Z"), ZoneOffset.UTC)
        );

        assertThatThrownBy(() -> client.authorizeUri("State123"))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLABORATION_WECOM_NOT_CONFIGURED");
                assertThat(exception.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            });
    }

    private CollaborationIdentityProperties properties() {
        var properties = new CollaborationIdentityProperties();
        properties.getWecom().setCorpId("corp-id");
        properties.getWecom().setAgentId("1000007");
        properties.getWecom().setAppSecret("private-secret");
        properties.getWecom().setCallbackUrl(
            "https://collab.zhuoyusmart.top/api/collaboration/auth/wecom/callback"
        );
        return properties;
    }
}
