package com.zhuoyu.delivery.collaboration.identity.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Component
public class RestClientTencentHttpTransport implements TencentHttpTransport {

    private static final Set<String> ALLOWED_HOSTS = Set.of("api.weixin.qq.com", "qyapi.weixin.qq.com");
    private static final int MAX_ATTEMPTS = 2;
    private static final Duration RETRY_DELAY = Duration.ofMillis(150);
    private static final Logger log = LoggerFactory.getLogger(RestClientTencentHttpTransport.class);
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final Duration retryDelay;
    private final RetrySleeper retrySleeper;

    @Autowired
    public RestClientTencentHttpTransport(ObjectMapper objectMapper) {
        this(productionBuilder(), objectMapper);
    }

    RestClientTencentHttpTransport(RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
        this(restClientBuilder, objectMapper, RETRY_DELAY, duration -> Thread.sleep(duration.toMillis()));
    }

    RestClientTencentHttpTransport(
        RestClient.Builder restClientBuilder,
        ObjectMapper objectMapper,
        Duration retryDelay,
        RetrySleeper retrySleeper
    ) {
        this.restClient = restClientBuilder.build();
        this.objectMapper = objectMapper;
        this.retryDelay = Objects.requireNonNull(retryDelay, "retryDelay");
        this.retrySleeper = Objects.requireNonNull(retrySleeper, "retrySleeper");
    }

    @Override
    public JsonNode get(URI uri) {
        if (!isAllowedProviderUri(uri)) {
            throw providerUnavailable();
        }
        return executeWithRetry(uri, () -> restClient.get().uri(uri).retrieve().body(String.class));
    }

    @Override
    public JsonNode post(URI uri, JsonNode body) {
        if (!isAllowedProviderUri(uri) || body == null) {
            throw providerUnavailable();
        }
        byte[] requestBody = serializeRequestBody(body);
        return executeWithRetry(uri, () -> restClient.post()
                .uri(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .contentLength(requestBody.length)
                .body(requestBody)
                .retrieve()
                .body(String.class));
    }

    private byte[] serializeRequestBody(JsonNode body) {
        try {
            byte[] requestBody = objectMapper.writeValueAsBytes(body);
            if (requestBody.length == 0) {
                throw providerUnavailable();
            }
            return requestBody;
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw providerUnavailable();
        }
    }

    private JsonNode executeWithRetry(URI uri, ProviderCall call) {
        String providerStage = providerStage(uri);
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                String responseBody = call.execute();
                if (responseBody == null || responseBody.isBlank()) {
                    throw providerUnavailable();
                }
                JsonNode payload = objectMapper.readTree(responseBody);
                logBusinessRejection(providerStage, payload);
                return payload;
            } catch (BusinessException exception) {
                throw exception;
            } catch (Exception exception) {
                if (isRetryableTransportFailure(exception) && attempt < MAX_ATTEMPTS) {
                    log.warn(
                        "Tencent provider transient failure; retrying providerStage={} errcode=TRANSPORT_FAILURE traceId={} retry=1/1",
                        providerStage,
                        traceId()
                    );
                    pauseBeforeRetry(providerStage);
                    continue;
                }
                log.warn(
                    "Tencent provider request failed providerStage={} errcode={} traceId={} attempts={}",
                    providerStage,
                    diagnosticCode(exception),
                    traceId(),
                    attempt
                );
                // Do not attach the cause: provider URIs and request bodies contain credentials or one-use codes.
                throw providerUnavailable();
            }
        }
        throw providerUnavailable();
    }

    private void pauseBeforeRetry(String providerStage) {
        try {
            retrySleeper.sleep(retryDelay);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            log.warn(
                "Tencent provider retry interrupted providerStage={} errcode=RETRY_INTERRUPTED traceId={}",
                providerStage,
                traceId()
            );
            throw providerUnavailable();
        }
    }

    private void logBusinessRejection(String providerStage, JsonNode payload) {
        if (payload == null || !payload.has("errcode")) {
            return;
        }
        int errorCode = payload.path("errcode").asInt(0);
        if (errorCode != 0) {
            log.warn(
                "Tencent provider rejected request providerStage={} errcode={} traceId={}",
                providerStage,
                errorCode,
                traceId()
            );
        }
    }

    private static boolean isRetryableTransportFailure(Exception exception) {
        return exception instanceof ResourceAccessException;
    }

    private static String diagnosticCode(Exception exception) {
        if (exception instanceof ResourceAccessException) {
            return "TRANSPORT_FAILURE";
        }
        if (exception instanceof RestClientResponseException responseException) {
            return "HTTP_" + responseException.getStatusCode().value();
        }
        return "INVALID_RESPONSE";
    }

    private static String providerStage(URI uri) {
        String host = uri == null ? "" : Objects.toString(uri.getHost(), "");
        String path = uri == null ? "" : Objects.toString(uri.getPath(), "");
        if ("api.weixin.qq.com".equals(host)) {
            return switch (path) {
                case "/cgi-bin/token" -> "WECHAT_ACCESS_TOKEN";
                case "/sns/jscode2session" -> "WECHAT_CODE_EXCHANGE";
                case "/wxa/business/getuserphonenumber" -> "WECHAT_PHONE_NUMBER";
                case "/cgi-bin/message/subscribe/send" -> "WECHAT_SUBSCRIPTION_MESSAGE";
                default -> "WECHAT_API";
            };
        }
        if ("qyapi.weixin.qq.com".equals(host)) {
            return path.endsWith("/gettoken") ? "WECOM_ACCESS_TOKEN" : "WECOM_API";
        }
        return "TENCENT_API";
    }

    private static String traceId() {
        String traceId = TraceIdHolder.getTraceId();
        return traceId == null || traceId.isBlank() ? "unavailable" : traceId;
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

    @FunctionalInterface
    interface RetrySleeper {
        void sleep(Duration delay) throws InterruptedException;
    }

    @FunctionalInterface
    private interface ProviderCall {
        String execute() throws Exception;
    }
}
