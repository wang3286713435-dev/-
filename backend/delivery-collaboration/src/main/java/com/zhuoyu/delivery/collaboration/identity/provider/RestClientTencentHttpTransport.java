package com.zhuoyu.delivery.collaboration.identity.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class RestClientTencentHttpTransport implements TencentHttpTransport {

    private static final Set<String> ALLOWED_HOSTS = Set.of("api.weixin.qq.com", "qyapi.weixin.qq.com");
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public RestClientTencentHttpTransport(ObjectMapper objectMapper) {
        this(productionBuilder(), objectMapper);
    }

    RestClientTencentHttpTransport(RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
        this.restClient = restClientBuilder.build();
        this.objectMapper = objectMapper;
    }

    @Override
    public JsonNode get(URI uri) {
        if (!isAllowedProviderUri(uri)) {
            throw providerUnavailable();
        }
        try {
            String body = restClient.get().uri(uri).retrieve().body(String.class);
            if (body == null || body.isBlank()) {
                throw providerUnavailable();
            }
            return objectMapper.readTree(body);
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            // Deliberately do not attach the original exception: request URIs contain provider secrets.
            throw providerUnavailable();
        }
    }

    @Override
    public JsonNode post(URI uri, JsonNode body) {
        if (!isAllowedProviderUri(uri) || body == null) {
            throw providerUnavailable();
        }
        try {
            String responseBody = restClient.post()
                .uri(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
            if (responseBody == null || responseBody.isBlank()) {
                throw providerUnavailable();
            }
            return objectMapper.readTree(responseBody);
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            // Deliberately omit the cause because URI/body contain access tokens or one-use codes.
            throw providerUnavailable();
        }
    }

    static boolean isAllowedProviderUri(URI uri) {
        return uri != null
            && "https".equalsIgnoreCase(uri.getScheme())
            && ALLOWED_HOSTS.contains(uri.getHost())
            && (uri.getPort() == -1 || uri.getPort() == 443)
            && uri.getUserInfo() == null;
    }

    private static RestClient.Builder productionBuilder() {
        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder().requestFactory(requestFactory);
    }

    private BusinessException providerUnavailable() {
        return new BusinessException(
            "COLLABORATION_IDENTITY_PROVIDER_UNAVAILABLE",
            "腾讯身份服务暂不可用",
            HttpStatus.BAD_GATEWAY
        );
    }
}
