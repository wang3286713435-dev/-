package com.zhuoyu.delivery.core.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.cors.DefaultCorsProcessor;

class SecurityConfigViewerOriginsTest {

    private static final String VIEWER = "https://viewer.zhuoyusmart.top";
    private static final String COLLAB = "https://collab.zhuoyusmart.top";

    @Test
    void oldSingleOriginRemainsTheFallbackForBothPolicies() {
        new ApplicationContextRunner().withPropertyValues(
            "delivery.bim-lw.viewer.origin=" + VIEWER
        ).run(context -> {
            SecurityConfig security = new SecurityConfig(
                org.mockito.Mockito.mock(JwtAuthenticationFilter.class), new ObjectMapper()
            );
            context.getAutowireCapableBeanFactory().autowireBean(security);
            var source = security.corsConfigurationSource();
            for (String path : new String[] {
                "/api/collaboration/projects/505/bim-lw/viewer-session/artifacts",
                "/api/public/bim-lw/model-preview/shares:exchange"
            }) {
                assertThat(source.getCorsConfiguration(new MockHttpServletRequest("GET", path))
                    .getAllowedOrigins()).containsExactly(VIEWER);
            }
        });
    }

    @Test
    void preflightMatrixPreservesMethodsHeadersAndCredentialBoundaries() {
        new ApplicationContextRunner().withPropertyValues(
            "delivery.bim-lw.viewer.origin=" + COLLAB,
            "delivery.bim-lw.viewer.resource-allowed-origins=" + VIEWER + "," + COLLAB,
            "delivery.bim-lw.public-viewer.origin=" + COLLAB
        ).run(context -> {
            SecurityConfig security = new SecurityConfig(
                org.mockito.Mockito.mock(JwtAuthenticationFilter.class), new ObjectMapper()
            );
            context.getAutowireCapableBeanFactory().autowireBean(security);
            var source = security.corsConfigurationSource();
            for (String prefix : new String[] {
                "/api/data-steward", "/api/collaboration", "/api/mobile/v1"
            }) {
                String path = prefix + "/projects/505/bim-lw/viewer-session/artifacts/test/content";
                for (String origin : new String[] {VIEWER, COLLAB}) {
                    for (String method : new String[] {"GET", "HEAD"}) {
                        var request = preflight(path, origin, method,
                            "Range, X-Zhuoyu-BIM-Viewer-Session");
                        var response = new MockHttpServletResponse();
                        assertThat(new DefaultCorsProcessor().processRequest(
                            source.getCorsConfiguration(request), request, response)).isTrue();
                        assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo(origin);
                        assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
                    }
                }
                for (String origin : new String[] {
                    VIEWER + ".evil.example", "https://evil.example", "null",
                    "http://viewer.zhuoyusmart.top", VIEWER + ":444"
                }) {
                    var request = preflight(path, origin, "GET", "Range");
                    var response = new MockHttpServletResponse();
                    assertThat(new DefaultCorsProcessor().processRequest(
                        source.getCorsConfiguration(request), request, response)).isFalse();
                    assertThat(response.getStatus()).isEqualTo(403);
                }
                var cors = source.getCorsConfiguration(new MockHttpServletRequest("GET", path));
                assertThat(cors.checkHttpMethod(org.springframework.http.HttpMethod.POST)).isNull();
                assertThat(cors.checkHeaders(java.util.List.of("Authorization"))).isNull();
            }
            var publicCors = source.getCorsConfiguration(new MockHttpServletRequest(
                "POST", "/api/public/bim-lw/model-preview/shares:exchange"));
            assertThat(publicCors.checkOrigin(COLLAB)).isEqualTo(COLLAB);
            assertThat(publicCors.checkOrigin(VIEWER)).isNull();
            assertThat(publicCors.checkHeaders(java.util.List.of("X-Zhuoyu-BIM-Viewer-Session")))
                .isNull();
            assertThat(source.getCorsConfiguration(new MockHttpServletRequest("GET", "/api/core/users"))
                .checkOrigin(VIEWER)).isNull();
        });
    }

    private static MockHttpServletRequest preflight(
        String path, String origin, String method, String headers
    ) {
        var request = new MockHttpServletRequest("OPTIONS", path);
        request.addHeader("Origin", origin);
        request.addHeader("Access-Control-Request-Method", method);
        request.addHeader("Access-Control-Request-Headers", headers);
        return request;
    }

    @Test
    void malformedOrWildcardOriginsFailClosedDuringConfiguration() {
        for (String origin : new String[] {
            "*", "https://*.zhuoyusmart.top", "null", VIEWER + "/path",
            VIEWER + "?query=value", VIEWER + "#fragment", "https://user@viewer.zhuoyusmart.top",
            "https://viewer.zhuoyusmart.top:0", VIEWER + ","
        }) {
            new ApplicationContextRunner().withPropertyValues(
                "delivery.bim-lw.viewer.resource-allowed-origins=" + origin
            ).run(context -> {
                SecurityConfig security = new SecurityConfig(
                    org.mockito.Mockito.mock(JwtAuthenticationFilter.class), new ObjectMapper()
                );
                context.getAutowireCapableBeanFactory().autowireBean(security);
                assertThatThrownBy(security::corsConfigurationSource)
                    .isInstanceOf(IllegalArgumentException.class);
            });
        }
    }

    @Test
    void exactInternalReadersCoexistWithoutChangingPublicCookieOrigin() {
        new ApplicationContextRunner().withPropertyValues(
            "delivery.bim-lw.viewer.origin=" + COLLAB,
            "delivery.bim-lw.viewer.resource-allowed-origins=" + VIEWER + "," + COLLAB,
            "delivery.bim-lw.public-viewer.origin=" + COLLAB
        ).run(context -> {
            SecurityConfig security = new SecurityConfig(
                org.mockito.Mockito.mock(JwtAuthenticationFilter.class), new ObjectMapper()
            );
            context.getAutowireCapableBeanFactory().autowireBean(security);
            var source = security.corsConfigurationSource();

            for (String prefix : new String[] {
                "/api/data-steward", "/api/collaboration", "/api/mobile/v1"
            }) {
                var cors = source.getCorsConfiguration(new MockHttpServletRequest(
                    "GET", prefix + "/projects/505/bim-lw/viewer-session/artifacts/test/content"
                ));
                assertThat(cors.getAllowedOrigins()).containsExactly(VIEWER, COLLAB);
                assertThat(cors.getAllowedOriginPatterns()).isNullOrEmpty();
                assertThat(Boolean.TRUE.equals(cors.getAllowCredentials())).isFalse();
                assertThat(cors.getAllowedMethods()).containsExactly("GET", "HEAD", "OPTIONS");
            }

            var publicCors = source.getCorsConfiguration(new MockHttpServletRequest(
                "POST", "/api/public/bim-lw/model-preview/shares:exchange"
            ));
            assertThat(publicCors.getAllowedOrigins()).containsExactly(COLLAB);
            assertThat(publicCors.getAllowCredentials()).isTrue();
            assertThat(publicCors.checkOrigin(VIEWER)).isNull();
        });
    }
}
