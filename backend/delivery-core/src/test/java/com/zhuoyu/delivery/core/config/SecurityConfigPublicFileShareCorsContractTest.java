package com.zhuoyu.delivery.core.config;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SecurityConfigPublicFileShareCorsContractTest {

    private static final String DOWNLOAD_ORIGIN = "https://download.zhuoyusmart.top";

    @Test
    void publicFileShareRoutesAllowOnlyTheExactDownloadOrigin() {
        SecurityConfig security = new SecurityConfig(
            null, new ObjectMapper()
        );

        var request = request("/api/public/file-shares/opaque-token/access-sessions");
        var configuration = security.corsConfigurationSource().getCorsConfiguration(request);

        assertThat(configuration).isNotNull();
        assertThat(configuration.getAllowedOrigins()).isEqualTo(List.of(DOWNLOAD_ORIGIN));
        assertThat(configuration.getAllowedOriginPatterns()).isNullOrEmpty();
        assertThat(configuration.getAllowedMethods()).containsExactly(
            "GET", "POST", "OPTIONS"
        );
        assertThat(configuration.getAllowedHeaders()).containsExactly(
            "Accept", "Content-Type", "Idempotency-Key"
        );
        assertThat(configuration.checkOrigin(DOWNLOAD_ORIGIN)).isEqualTo(DOWNLOAD_ORIGIN);
        assertThat(configuration.checkOrigin("https://download.zhuoyusmart.top.evil.example"))
            .isNull();
        assertThat(configuration.checkOrigin("https://evil-download.zhuoyusmart.top"))
            .isNull();

        var privateConfiguration = security.corsConfigurationSource().getCorsConfiguration(
            request("/api/mobile/v1/projects/503/files-v2/files/file/shares:resolve")
        );
        assertThat(privateConfiguration).isNotNull();
        assertThat(privateConfiguration.checkOrigin(DOWNLOAD_ORIGIN)).isNull();
    }

    private static MockHttpServletRequest request(String path) {
        var request = new MockHttpServletRequest("OPTIONS", path);
        request.setServletPath(path);
        return request;
    }
}
