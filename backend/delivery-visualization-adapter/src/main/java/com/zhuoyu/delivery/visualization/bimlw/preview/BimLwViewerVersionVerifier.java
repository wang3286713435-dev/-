package com.zhuoyu.delivery.visualization.bimlw.preview;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class BimLwViewerVersionVerifier {

    private final TemporaryModelPublicationProperties properties;
    private final HttpProbe probe;
    private final Clock clock;

    @Autowired
    public BimLwViewerVersionVerifier(TemporaryModelPublicationProperties properties) {
        this(properties, defaultProbe(), Clock.systemUTC());
    }

    public BimLwViewerVersionVerifier(
        TemporaryModelPublicationProperties properties,
        HttpProbe probe,
        Clock clock
    ) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.probe = Objects.requireNonNull(probe, "probe");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public VerificationResult verify() {
        String expected = properties.getExpectedViewerBuildId();
        String targetUrl = properties.resolvedViewerCheckUrl();
        Instant now = clock.instant();
        URI uri;
        try {
            uri = URI.create(targetUrl);
        } catch (IllegalArgumentException invalidUri) {
            return VerificationResult.failure(
                expected, null, now,
                "VIEWER_CHECK_URL_INVALID",
                "Viewer 校验地址配置无效。"
            );
        }
        if (!isAllowedProbeUri(uri)) {
            return VerificationResult.failure(
                expected, null, now,
                "VIEWER_CHECK_URL_INVALID",
                "Viewer 校验地址仅允许 HTTPS 或受控本地回环地址。"
            );
        }
        try {
            ProbeResponse response = probe.get(uri, properties.getViewerCheckTimeout());
            if (response.statusCode() != 200) {
                return VerificationResult.failure(
                    expected, null, now,
                    "VIEWER_UNREACHABLE",
                    "Viewer 版本校验返回状态异常（HTTP " + response.statusCode() + "）。"
                );
            }
            String observed = response.headerBuildId();
            if (observed != null && !observed.isBlank()) {
                if (!expected.equals(observed.trim())) {
                    return VerificationResult.failure(
                        expected, observed.trim(), now,
                        "VIEWER_VERSION_MISMATCH",
                        "Viewer 版本校验未通过：预期 " + expected + "，实际为 " + observed.trim() + "。"
                    );
                }
                return VerificationResult.success(expected, expected, now);
            }
            String body = response.body() == null ? "" : response.body();
            if (body.contains(expected)) {
                return VerificationResult.success(expected, expected, now);
            }
            return VerificationResult.failure(
                expected, null, now,
                "VIEWER_VERSION_MISMATCH",
                "Viewer 页面未匹配预期版本（" + expected + "）。"
            );
        } catch (Exception exception) {
            return VerificationResult.failure(
                expected, null, now,
                "VIEWER_VERIFICATION_FAILED",
                "无法连接 Viewer 校验版本，请稍后重试。"
            );
        }
    }

    private static boolean isAllowedProbeUri(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return false;
        }
        if ("https".equalsIgnoreCase(uri.getScheme())) {
            return true;
        }
        if ("http".equalsIgnoreCase(uri.getScheme())) {
            String host = uri.getHost();
            return "localhost".equalsIgnoreCase(host)
                || "127.0.0.1".equals(host)
                || isPrivateIpv4(host);
        }
        return false;
    }

    private static boolean isPrivateIpv4(String host) {
        if (host == null) {
            return false;
        }
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                octets[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                return false;
            }
            if (octets[i] < 0 || octets[i] > 255) {
                return false;
            }
        }
        return octets[0] == 10
            || (octets[0] == 192 && octets[1] == 168)
            || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31);
    }

    private static HttpProbe defaultProbe() {
        HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
        return (uri, timeout) -> {
            HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
                .GET()
                .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            String buildHeader = response.headers().firstValue("X-Zhuoyu-Viewer-Build").orElse(null);
            return new ProbeResponse(response.statusCode(), buildHeader, response.body());
        };
    }

    @FunctionalInterface
    public interface HttpProbe {
        ProbeResponse get(URI uri, Duration timeout) throws IOException, InterruptedException;
    }

    public record ProbeResponse(int statusCode, String headerBuildId, String body) {
    }

    public record VerificationResult(
        boolean verified,
        String expectedBuildId,
        String observedBuildId,
        Instant verifiedAt,
        String failureCode,
        String message
    ) {
        static VerificationResult success(String expectedBuildId, String observedBuildId, Instant verifiedAt) {
            return new VerificationResult(true, expectedBuildId, observedBuildId, verifiedAt, null, "Viewer 版本校验通过");
        }

        static VerificationResult failure(
            String expectedBuildId,
            String observedBuildId,
            Instant verifiedAt,
            String failureCode,
            String message
        ) {
            return new VerificationResult(false, expectedBuildId, observedBuildId, verifiedAt, failureCode, message);
        }
    }
}
