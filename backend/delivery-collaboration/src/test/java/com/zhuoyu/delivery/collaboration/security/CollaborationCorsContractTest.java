package com.zhuoyu.delivery.collaboration.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.core.config.SecurityConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class CollaborationCorsContractTest {

    @Test
    void collaborationProductionOriginIsAllowedByDefault() {
        SecurityConfig securityConfig = new SecurityConfig(
            mock(JwtAuthenticationFilter.class),
            new ObjectMapper()
        );

        var request = new MockHttpServletRequest("POST", "/api/collaboration/auth/exchange");
        var configuration = securityConfig.corsConfigurationSource().getCorsConfiguration(request);

        assertThat(configuration).isNotNull();
        assertThat(configuration.getAllowedOriginPatterns())
            .contains("https://collab.zhuoyusmart.top");
    }

    @Test
    void viewerContentRoutesAllowOnlyTheDedicatedViewerOriginAndReadMethods() {
        SecurityConfig securityConfig = new SecurityConfig(
            mock(JwtAuthenticationFilter.class),
            new ObjectMapper()
        );
        var request = new MockHttpServletRequest(
            "GET", "/api/data-steward/projects/505/bim-lw/viewer-session/artifacts"
        );
        var configuration = securityConfig.corsConfigurationSource()
            .getCorsConfiguration(request);

        assertThat(configuration).isNotNull();
        assertThat(configuration.getAllowedOrigins())
            .containsExactly("https://viewer.zhuoyusmart.top");
        assertThat(configuration.getAllowedMethods()).containsExactly("GET", "HEAD", "OPTIONS");
        assertThat(configuration.getAllowedHeaders())
            .containsExactlyInAnyOrder("Accept", "Range", "X-Zhuoyu-BIM-Viewer-Session");
    }

    @Test
    void viewerOriginIsNotAllowedForOrdinaryApiRoutes() {
        SecurityConfig securityConfig = new SecurityConfig(
            mock(JwtAuthenticationFilter.class),
            new ObjectMapper()
        );
        var request = new MockHttpServletRequest("GET", "/api/data-steward/projects/505/files");
        var configuration = securityConfig.corsConfigurationSource()
            .getCorsConfiguration(request);

        assertThat(configuration).isNotNull();
        assertThat(configuration.checkOrigin("https://viewer.zhuoyusmart.top")).isNull();
    }

    @Test
    void collaborationTeamWritesAllowPatchPutAndWorkspaceHeaderPreflight() {
        SecurityConfig securityConfig = new SecurityConfig(
            mock(JwtAuthenticationFilter.class),
            new ObjectMapper()
        );

        var request = new MockHttpServletRequest(
            "OPTIONS",
            "/api/collaboration/projects/503/members/81/roles"
        );
        var configuration = securityConfig.corsConfigurationSource().getCorsConfiguration(request);

        assertThat(configuration).isNotNull();
        assertThat(configuration.getAllowedMethods()).contains("PATCH", "PUT", "OPTIONS");
        assertThat(configuration.checkHeaders(List.of("X-Collaboration-Session")))
            .containsExactly("X-Collaboration-Session");
    }

    @Test
    void onlyExplicitCollaborationIdentityAndWorkspaceSessionRoutesBypassJwt() throws Exception {
        String source = Files.readString(Path.of(
            "../delivery-core/src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains("\"/api/collaboration/auth/password-login\"")
            .contains("\"/api/collaboration/auth/csrf:bootstrap\"")
            .contains("\"/api/collaboration/auth/logout\"")
            .contains("\"/api/collaboration/me/projects\"")
            .contains("\"/api/collaboration/projects/*:enter\"")
            .contains("\"/api/collaboration/projects/*/members\"")
            .contains("\"/api/collaboration/projects/*/roles\"")
            .contains("\"/api/collaboration/projects/*/units\"");
        assertThat(source)
            .doesNotContain("/api/collaboration/auth/**")
            .doesNotContain("\"/api/collaboration/auth/web-invitations/preview\"")
            .doesNotContain("\"/api/collaboration/auth/web-invitations/activate\"")
            .doesNotContain("\"/api/collaboration/auth/wechat/code-exchange\"")
            .doesNotContain("\"/api/collaboration/auth/wecom/start\"")
            .doesNotContain("\"/api/collaboration/auth/wecom/callback\"")
            .doesNotContain("\"/api/collaboration/projects/*/engineering-tree\"")
            .doesNotContain("\"/api/collaboration/projects/*/members/**\"")
            .doesNotContain("\"/api/collaboration/projects/*/roles/**\"")
            .doesNotContain("\"/api/collaboration/projects/*/units/**\"")
            .doesNotContain("\"/api/collaboration/projects/*/web-invitations/**\"");
    }

    @Test
    void assetAndBusinessFacadesUseMethodSpecificExactJwtBypassRoutes() throws Exception {
        String source = Files.readString(Path.of(
            "../delivery-core/src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains("HttpMethod.GET")
            .contains("\"/api/collaboration/projects/*/files-v2/root\"")
            .contains("\"/api/collaboration/projects/*/files-v2/search\"")
            .contains("\"/api/collaboration/projects/*/files-v2/directories/*/entries\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*\"")
            .contains("\"/api/collaboration/projects/*/contract-profile\"")
            .contains("\"/api/collaboration/asset-content/*\"")
            .contains("HttpMethod.POST")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*/preview-tickets\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*/download-tickets\"")
            .contains("HttpMethod.PUT");
        assertThat(source)
            .doesNotContain("/api/collaboration/**")
            .doesNotContain("\"/api/collaboration/projects/*/files\"")
            .doesNotContain("\"/api/collaboration/projects/*/business-profile\"")
            .doesNotContain("\"/api/collaboration/projects/*/files/*/preview-tickets\"")
            .doesNotContain("\"/api/collaboration/projects/*/files/*/download-tickets\"")
            .doesNotContain("/api/collaboration/projects/*/files-v2/**")
            .doesNotContain("/api/collaboration/projects/*/files/**")
            .doesNotContain("/api/collaboration/projects/*/business-profile/**")
            .doesNotContain("/api/collaboration/projects/*/contract-profile/**");
    }
}
