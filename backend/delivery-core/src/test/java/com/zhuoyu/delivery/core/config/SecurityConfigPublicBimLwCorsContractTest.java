package com.zhuoyu.delivery.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

class SecurityConfigPublicBimLwCorsContractTest {

    @Test
    void publicViewerCorsAllowsOnlyTheExactViewerOriginWithCredentials() {
        SecurityConfig security = new SecurityConfig(
            org.mockito.Mockito.mock(JwtAuthenticationFilter.class), new ObjectMapper()
        );
        ReflectionTestUtils.setField(
            security, "configuredBimLwViewerOrigin", "https://viewer.zhuoyusmart.top"
        );
        MockHttpServletRequest request = new MockHttpServletRequest(
            "POST", "/api/public/bim-lw/model-preview/shares:exchange"
        );

        var configuration = security.corsConfigurationSource().getCorsConfiguration(request);

        assertThat(configuration).isNotNull();
        assertThat(configuration.getAllowedOrigins())
            .containsExactly("https://viewer.zhuoyusmart.top");
        assertThat(configuration.getAllowedOriginPatterns()).isNullOrEmpty();
        assertThat(configuration.getAllowedMethods())
            .containsExactly("GET", "HEAD", "POST", "OPTIONS");
        assertThat(configuration.getAllowCredentials()).isTrue();
        assertThat(configuration.checkOrigin("https://viewer.zhuoyusmart.top"))
            .isEqualTo("https://viewer.zhuoyusmart.top");
        assertThat(configuration.checkOrigin("https://viewer.zhuoyusmart.top.evil.example"))
            .isNull();
    }

    @Test
    void publicViewerRuleDoesNotApplyToPrivateApis() {
        SecurityConfig security = new SecurityConfig(
            org.mockito.Mockito.mock(JwtAuthenticationFilter.class), new ObjectMapper()
        );
        ReflectionTestUtils.setField(
            security, "configuredBimLwViewerOrigin", "https://viewer.zhuoyusmart.top"
        );
        MockHttpServletRequest request = new MockHttpServletRequest(
            "GET", "/api/core/users"
        );

        var configuration = security.corsConfigurationSource().getCorsConfiguration(request);

        assertThat(configuration).isNotNull();
        assertThat(configuration.getAllowedOrigins()).isNullOrEmpty();
        assertThat(configuration.getAllowCredentials()).isNull();
    }
}
