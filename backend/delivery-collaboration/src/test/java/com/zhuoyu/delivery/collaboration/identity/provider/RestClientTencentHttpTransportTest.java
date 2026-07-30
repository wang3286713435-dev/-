package com.zhuoyu.delivery.collaboration.identity.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.HttpMethod;
import org.slf4j.LoggerFactory;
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
        var body = new ObjectMapper().createObjectNode().put("code", "one-use-phone-code-测试");
        byte[] expectedBody = body.toString().getBytes(StandardCharsets.UTF_8);
        server.expect(requestTo("https://api.weixin.qq.com/wxa/business/getuserphonenumber?access_token=token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Content-Length", String.valueOf(expectedBody.length)))
            .andExpect(content().bytes(expectedBody))
            .andRespond(withSuccess("{\"errcode\":0,\"phone_info\":{\"purePhoneNumber\":\"13800138000\"}}",
                MediaType.APPLICATION_JSON));
        var transport = new RestClientTencentHttpTransport(builder, new ObjectMapper());

        assertThat(transport.post(
            URI.create("https://api.weixin.qq.com/wxa/business/getuserphonenumber?access_token=token"),
            body
        ).path("phone_info").path("purePhoneNumber").asText()).isEqualTo("13800138000");
        server.verify();
    }

    @Test
    void retriesOneTransientPhoneTransportFailureAndThenReturnsSuccess() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        URI uri = URI.create(
            "https://api.weixin.qq.com/wxa/business/getuserphonenumber?access_token=private-token"
        );
        server.expect(requestTo(uri.toString()))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withException(new IOException("temporary connection reset")));
        server.expect(requestTo(uri.toString()))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(
                "{\"errcode\":0,\"phone_info\":{\"purePhoneNumber\":\"13800138000\",\"countryCode\":\"86\"}}",
                MediaType.APPLICATION_JSON
            ));
        var transport = new RestClientTencentHttpTransport(builder, new ObjectMapper());
        var body = new ObjectMapper().createObjectNode().put("code", "private-phone-code");

        assertThat(transport.post(uri, body).path("errcode").asInt()).isZero();
        server.verify();
    }

    @Test
    void stopsAfterOneRetryWhenTransportKeepsFailing() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        URI uri = URI.create("https://api.weixin.qq.com/cgi-bin/token?secret=private-secret");
        server.expect(requestTo(uri.toString()))
            .andRespond(withException(new IOException("first temporary failure")));
        server.expect(requestTo(uri.toString()))
            .andRespond(withException(new IOException("second temporary failure")));
        var transport = new RestClientTencentHttpTransport(
            builder,
            new ObjectMapper(),
            Duration.ZERO,
            ignored -> { }
        );

        assertThatThrownBy(() -> transport.get(uri))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLABORATION_IDENTITY_PROVIDER_UNAVAILABLE"));
        server.verify();
    }

    @Test
    void doesNotRetryBusinessRejectionAndLogsOnlySanitizedDiagnostics() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        URI uri = URI.create(
            "https://api.weixin.qq.com/wxa/business/getuserphonenumber?access_token=private-token"
        );
        server.expect(requestTo(uri.toString()))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess("{\"errcode\":40029,\"errmsg\":\"invalid code\"}", MediaType.APPLICATION_JSON));
        var transport = new RestClientTencentHttpTransport(
            builder,
            new ObjectMapper(),
            Duration.ZERO,
            ignored -> { }
        );
        var body = new ObjectMapper().createObjectNode().put("code", "private-phone-code");
        Logger logger = (Logger) LoggerFactory.getLogger(RestClientTencentHttpTransport.class);
        ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        TraceIdHolder.setTraceId("trace-safe-1");

        try {
            assertThat(transport.post(uri, body).path("errcode").asInt()).isEqualTo(40029);
            server.verify();
            String logs = appender.list.stream()
                .map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
            assertThat(logs)
                .contains("providerStage=WECHAT_PHONE_NUMBER")
                .contains("errcode=40029")
                .contains("traceId=trace-safe-1")
                .doesNotContain("private-token")
                .doesNotContain("private-phone-code")
                .doesNotContain("13800138000");
        } finally {
            TraceIdHolder.clear();
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
