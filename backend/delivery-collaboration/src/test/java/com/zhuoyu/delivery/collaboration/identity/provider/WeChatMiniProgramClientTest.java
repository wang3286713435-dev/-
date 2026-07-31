package com.zhuoyu.delivery.collaboration.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.time.Instant;
import java.util.List;
import java.util.Map;

class WeChatMiniProgramClientTest {

    @Test
    void exchangesLoginCodeOnlyOnOfficialEndpointAndReturnsOnlyOpenId() throws Exception {
        var properties = new CollaborationIdentityProperties();
        properties.getWechat().setAppId("wx-app-id");
        properties.getWechat().setAppSecret("private-secret");
        AtomicReference<URI> requested = new AtomicReference<>();
        var payload = new ObjectMapper().readTree("""
            {"openid":"openid-7","session_key":"must-not-escape","unionid":"optional"}
            """);
        TencentHttpTransport transport = uri -> {
            requested.set(uri);
            return payload;
        };

        WeChatMiniProgramClient client = new WeChatMiniProgramClient(transport, properties);

        var identity = client.exchangeCode("login-code");

        assertThat(identity.openId()).isEqualTo("openid-7");
        assertThat(requested.get().getScheme()).isEqualTo("https");
        assertThat(requested.get().getHost()).isEqualTo("api.weixin.qq.com");
        assertThat(requested.get().getPath()).isEqualTo("/sns/jscode2session");
        assertThat(requested.get().getQuery())
            .contains("appid=wx-app-id")
            .contains("secret=private-secret")
            .contains("js_code=login-code")
            .contains("grant_type=authorization_code");
        assertThat(identity.toString()).doesNotContain("session_key", "must-not-escape");
    }

    @Test
    void exchangesOneUsePhoneCodeThroughOfficialServerPost() {
        var properties = new CollaborationIdentityProperties();
        properties.getWechat().setAppId("wx-app-id");
        properties.getWechat().setAppSecret("private-secret");
        ObjectMapper mapper = new ObjectMapper();
        List<URI> getRequests = new ArrayList<>();
        AtomicReference<URI> postRequest = new AtomicReference<>();
        AtomicReference<JsonNode> postBody = new AtomicReference<>();
        TencentHttpTransport transport = new TencentHttpTransport() {
            @Override
            public JsonNode get(URI uri) {
                getRequests.add(uri);
                return mapper.createObjectNode()
                    .put("errcode", 0).put("access_token", "mini-access-token").put("expires_in", 7200);
            }

            @Override
            public JsonNode post(URI uri, JsonNode body) {
                postRequest.set(uri);
                postBody.set(body);
                return mapper.createObjectNode().put("errcode", 0).set("phone_info", mapper.createObjectNode()
                    .put("purePhoneNumber", "13800138000")
                    .put("countryCode", "86"));
            }
        };
        WeChatMiniProgramClient client = new WeChatMiniProgramClient(transport, properties);

        assertThat(client.exchangePhoneCode("one-use-phone-code"))
            .isEqualTo(new WeChatMiniProgramClient.WeChatPhone("13800138000", "86"));
        assertThat(getRequests).singleElement().satisfies(uri -> {
            assertThat(uri.getPath()).isEqualTo("/cgi-bin/token");
            assertThat(uri.getRawQuery()).contains(
                "grant_type=client_credential", "appid=wx-app-id", "secret=private-secret"
            );
        });
        assertThat(postRequest.get().getPath()).isEqualTo("/wxa/business/getuserphonenumber");
        assertThat(postRequest.get().getRawQuery()).contains("access_token=mini-access-token");
        assertThat(postBody.get().path("code").asText()).isEqualTo("one-use-phone-code");
    }

    @Test
    void sendsSubscriptionTemplateWithoutChatBodyOrIdentityLeakage() {
        var properties = new CollaborationIdentityProperties();
        properties.getWechat().setAppId("wx-app-id");
        properties.getWechat().setAppSecret("private-secret");
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<URI> postRequest = new AtomicReference<>();
        AtomicReference<JsonNode> postBody = new AtomicReference<>();
        TencentHttpTransport transport = new TencentHttpTransport() {
            @Override
            public JsonNode get(URI uri) {
                return mapper.createObjectNode()
                    .put("errcode", 0)
                    .put("access_token", "mini-access-token")
                    .put("expires_in", 7200);
            }

            @Override
            public JsonNode post(URI uri, JsonNode body) {
                postRequest.set(uri);
                postBody.set(body);
                return mapper.createObjectNode().put("errcode", 0);
            }
        };
        WeChatMiniProgramClient client = new WeChatMiniProgramClient(transport, properties);

        var result = client.sendSubscriptionMessage(
            new WeChatMiniProgramClient.SubscriptionMessage(
                "openid-sensitive",
                "template-1",
                "pages/messages/conversation?projectId=503&conversationId=cnv_opaque",
                "trial",
                "zh_CN",
                Map.of(
                    "thing1", "示范项目",
                    "thing2", "张三",
                    "phrase3", "有人提及你",
                    "time4", "2026-07-31 11:30"
                ),
                Instant.parse("2026-07-31T03:30:00Z")
            )
        );

        assertThat(result.success()).isTrue();
        assertThat(result.errorCode()).isZero();
        assertThat(postRequest.get().getPath()).isEqualTo("/cgi-bin/message/subscribe/send");
        assertThat(postRequest.get().getRawQuery()).contains("access_token=mini-access-token");
        assertThat(postBody.get().path("touser").asText()).isEqualTo("openid-sensitive");
        assertThat(postBody.get().path("template_id").asText()).isEqualTo("template-1");
        assertThat(postBody.get().path("data").path("thing1").path("value").asText())
            .isEqualTo("示范项目");
        assertThat(postBody.get().toString())
            .doesNotContain("聊天正文", "phoneCode", "access_token", "private-secret");
    }
}
