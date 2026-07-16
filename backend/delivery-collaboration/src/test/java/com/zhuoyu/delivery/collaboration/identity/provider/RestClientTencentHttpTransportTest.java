package com.zhuoyu.delivery.collaboration.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;

class RestClientTencentHttpTransportTest {

    @Test
    void parsesTencentJsonWithoutExposingCredentialBearingUriOnFailure() {
        RestClient.Builder successBuilder = RestClient.builder();
        MockRestServiceServer successServer = MockRestServiceServer.bindTo(successBuilder).build();
        successServer.expect(requestTo("https://api.weixin.qq.com/test?secret=private"))
            .andRespond(withSuccess("{\"openid\":\"openid-1\"}", MediaType.APPLICATION_JSON));
        var successTransport = new RestClientTencentHttpTransport(successBuilder, new ObjectMapper());

        assertThat(successTransport.get(URI.create("https://api.weixin.qq.com/test?secret=private"))
            .path("openid").asText()).isEqualTo("openid-1");

        RestClient.Builder failureBuilder = RestClient.builder();
        MockRestServiceServer failureServer = MockRestServiceServer.bindTo(failureBuilder).build();
        failureServer.expect(requestTo("https://api.weixin.qq.com/test?secret=private"))
            .andRespond(withServerError());
        var failureTransport = new RestClientTencentHttpTransport(failureBuilder, new ObjectMapper());

        assertThatThrownBy(() -> failureTransport.get(URI.create("https://api.weixin.qq.com/test?secret=private")))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLABORATION_IDENTITY_PROVIDER_UNAVAILABLE");
                assertThat(exception.getMessage()).doesNotContain("private");
            });

        assertThatThrownBy(() -> successTransport.get(URI.create("https://attacker.example/collect")))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLABORATION_IDENTITY_PROVIDER_UNAVAILABLE"));
        assertThat(RestClientTencentHttpTransport.isAllowedProviderUri(
            URI.create("https://attacker.example/collect"))).isFalse();
        assertThat(RestClientTencentHttpTransport.isAllowedProviderUri(
            URI.create("https://qyapi.weixin.qq.com/cgi-bin/gettoken"))).isTrue();
    }

    @Test
    void postsJsonOnlyToAllowedTencentHost() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.weixin.qq.com/wxa/business/getuserphonenumber?access_token=token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().json("{\"code\":\"one-use-phone-code\"}"))
            .andRespond(withSuccess("{\"errcode\":0,\"phone_info\":{\"purePhoneNumber\":\"13800138000\"}}",
                MediaType.APPLICATION_JSON));
        var transport = new RestClientTencentHttpTransport(builder, new ObjectMapper());
        var body = new ObjectMapper().createObjectNode().put("code", "one-use-phone-code");

        assertThat(transport.post(
            URI.create("https://api.weixin.qq.com/wxa/business/getuserphonenumber?access_token=token"),
            body
        ).path("phone_info").path("purePhoneNumber").asText()).isEqualTo("13800138000");
        server.verify();
    }
}
