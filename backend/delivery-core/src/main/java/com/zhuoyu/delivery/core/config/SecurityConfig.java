package com.zhuoyu.delivery.core.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties(JwtProperties.class)
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private Filter agentApiKeyFilter;

    @Value("${delivery.cors.allowed-origins:}")
    private String configuredCorsAllowedOrigins;

    @Value("${delivery.bim-lw.viewer.origin:https://viewer.zhuoyusmart.top}")
    private String configuredBimLwViewerOrigin = "https://viewer.zhuoyusmart.top";

    @Value("${delivery.bim-lw.viewer.resource-allowed-origins:}")
    private String configuredBimLwResourceAllowedOrigins = "";

    @Value("${delivery.bim-lw.public-viewer.origin:}")
    private String configuredBimLwPublicViewerOrigin = "";

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter,
                          ObjectMapper objectMapper) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(csrf -> csrf.disable())
            .cors(Customizer.withDefaults())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET,
                    "/api/collaboration/projects/*/files",
                    "/api/collaboration/projects/*/files-v2/root",
                    "/api/collaboration/projects/*/files-v2/search",
                    "/api/collaboration/projects/*/files-v2/directories/*/entries",
                    "/api/collaboration/projects/*/files-v2/files/*",
                    "/api/collaboration/projects/*/files-v2/files/*/related-files",
                    "/api/collaboration/projects/*/files-v2/files/*/nas-preview",
                    "/api/collaboration/projects/*/files-v2/files/*/nas-download",
                    "/api/collaboration/projects/*/files-v2/files/*/thumbnail-content/*",
                    "/api/collaboration/projects/*/files-v2/trash",
                    "/api/collaboration/projects/*/files-v2/changes",
                    "/api/collaboration/projects/*/files-v2/uploads/*",
                    "/api/collaboration/projects/*/files-v2/files/*/versions",
                    "/api/collaboration/projects/*/files-v2/tasks/*",
                    "/api/collaboration/projects/*/files-v2/zip-content/*",
                    "/api/collaboration/projects/*/business-profile",
                    "/api/collaboration/projects/*/contract-profile",
                    "/api/collaboration/projects/*/models",
                    "/api/collaboration/projects/*/model-files",
                    "/api/collaboration/projects/*/models/*",
                    "/api/collaboration/projects/*/models/*/versions",
                    "/api/collaboration/projects/*/model-uploads/*",
                    "/api/collaboration/projects/*/conversations",
                    "/api/collaboration/projects/*/conversations/*/messages",
                    "/api/collaboration/projects/*/mentions/me",
                    "/api/collaboration/projects/*/unread-summary",
                    "/api/collaboration/projects/*/mention-candidates",
                    "/api/collaboration/projects/*/bim-lw/ready-models",
                    "/api/collaboration/projects/*/bim-lw/models/*/versions",
                    "/api/collaboration/projects/*/bim-lw/viewer-session/artifacts",
                    "/api/collaboration/projects/*/bim-lw/viewer-session/components",
                    "/api/collaboration/projects/*/bim-lw/viewer-session/artifacts/*/content",
                    "/api/data-steward/projects/*/bim-lw/viewer-session/artifacts",
                    "/api/data-steward/projects/*/bim-lw/viewer-session/components",
                    "/api/data-steward/projects/*/bim-lw/viewer-session/artifacts/*/content",
                    "/api/mobile/v1/projects/*/bim-lw/viewer-session/artifacts",
                    "/api/mobile/v1/projects/*/bim-lw/viewer-session/components",
                    "/api/mobile/v1/projects/*/bim-lw/viewer-session/artifacts/*/content",
                    "/api/collaboration/projects/*/audit-events",
                    "/api/collaboration/asset-content/*",
                    "/api/public/model-share-assets/**",
                    "/api/public/bim-lw/model-preview/**",
                    "/api/public/file-shares/*"
                ).permitAll()
                .requestMatchers(HttpMethod.POST,
                    "/api/collaboration/projects/*/files/*/preview-tickets",
                    "/api/collaboration/projects/*/files/*/download-tickets",
                    "/api/collaboration/projects/*/files/*/versions/*/preview-tickets",
                    "/api/collaboration/projects/*/files/*/versions/*/download-tickets",
                    "/api/collaboration/projects/*/files-v2/files/*/preview-tickets",
                    "/api/collaboration/projects/*/files-v2/files/*/download-tickets",
                    "/api/collaboration/projects/*/files-v2/files/*/related-files/*/add",
                    "/api/collaboration/projects/*/files-v2/files/*/related-files/*/remove",
                    "/api/collaboration/projects/*/files-v2/files/*/thumbnail-tickets",
                    "/api/collaboration/projects/*/files-v2/files/*/revisions/*/preview-tickets",
                    "/api/collaboration/projects/*/files-v2/files/*/revisions/*/download-tickets",
                    "/api/collaboration/projects/*/files-v2/files/*/revisions/*/preview-tasks:retry",
                    "/api/collaboration/projects/*/files-v2/files/*/delivery-download-sessions",
                    "/api/collaboration/projects/*/files-v2/files/*/download-decisions",
                    "/api/collaboration/projects/*/files-v2/files/*/revisions/*/download-decisions",
                    "/api/collaboration/projects/*/files-v2/directories",
                    "/api/collaboration/projects/*/files-v2/directories/*:move",
                    "/api/collaboration/projects/*/files-v2/directories/*:trash",
                    "/api/collaboration/projects/*/files-v2/files/*:move",
                    "/api/collaboration/projects/*/files-v2/files/*:copy",
                    "/api/collaboration/projects/*/files-v2/files/*:trash",
                    "/api/collaboration/projects/*/files-v2/trash/*:restore",
                    "/api/collaboration/projects/*/files-v2/uploads",
                    "/api/collaboration/projects/*/files-v2/uploads/*/entries/*:finalize",
                    "/api/collaboration/projects/*/files-v2/uploads/*/entries/*:conflict",
                    "/api/collaboration/projects/*/files-v2/uploads/*:*",
                    "/api/collaboration/projects/*/files-v2/files/*/versions/uploads",
                    "/api/collaboration/projects/*/files-v2/files/*/revisions/*:switch-current",
                    "/api/collaboration/projects/*/files-v2/directories/*:copy",
                    "/api/collaboration/projects/*/files-v2/batch",
                    "/api/collaboration/projects/*/files-v2/zip-tasks",
                    "/api/collaboration/projects/*/files-v2/tasks/*:cancel",
                    "/api/collaboration/projects/*/files-v2/zip-tasks/*/download-tickets",
                    "/api/collaboration/projects/*/bim-lw/models/*/revisions/*/viewer-launches",
                    "/api/collaboration/projects/*/bim-lw/models/*/revisions/*/preview-shares",
                    "/api/collaboration/projects/*/bim-lw/viewer-launches:exchange",
                    "/api/public/bim-lw/model-preview/shares:exchange",
                    "/api/collaboration/projects/*/models:prepare-upload",
                    "/api/collaboration/projects/*/models/*/versions:prepare-upload",
                    "/api/collaboration/projects/*/models/*/versions/*/notes",
                    "/api/collaboration/projects/*/models/*/versions/*:retry-processing",
                    "/api/collaboration/projects/*/models/*/versions/*/viewer-tickets",
                    "/api/collaboration/projects/*/models/*/versions/*/download-tickets",
                    "/api/collaboration/projects/*/models/*:archive",
                    "/api/collaboration/projects/*/models/*:restore",
                    "/api/collaboration/projects/*/model-uploads/*:finalize",
                    "/api/public/model-shares/*:exchange",
                    "/api/public/model-share-sessions/*:refresh",
                    "/api/public/file-shares/*/access-sessions",
                    "/api/public/file-shares/*/access-sessions/*/download-sessions",
                    "/api/public/file-shares/*/download-sessions/*:record-success",
                    "/api/collaboration/projects/*/direct-conversations",
                    "/api/collaboration/projects/*/conversations/*/messages"
                ).permitAll()
                .requestMatchers(HttpMethod.HEAD,
                    "/api/public/bim-lw/model-preview/session/resources/*/content",
                    "/api/collaboration/projects/*/files-v2/zip-content/*",
                    "/api/collaboration/projects/*/bim-lw/viewer-session/artifacts/*/content",
                    "/api/data-steward/projects/*/bim-lw/viewer-session/artifacts/*/content",
                    "/api/mobile/v1/projects/*/bim-lw/viewer-session/artifacts/*/content"
                ).permitAll()
                .requestMatchers(HttpMethod.PUT,
                    "/api/collaboration/projects/*/business-profile",
                    "/api/collaboration/projects/*/model-uploads/*/content",
                    "/api/collaboration/projects/*/conversations/*/read-position",
                    "/api/collaboration/projects/*/files-v2/uploads/*/entries/*/parts/*"
                ).permitAll()
                .requestMatchers(HttpMethod.PATCH,
                    "/api/collaboration/projects/*/bim-lw/preview-shares/*/expiry",
                    "/api/collaboration/projects/*/models/*/engineering-node",
                    "/api/collaboration/projects/*/files-v2/directories/*/name",
                    "/api/collaboration/projects/*/files-v2/files/*/name"
                ).permitAll()
                .requestMatchers(HttpMethod.DELETE,
                    "/api/collaboration/projects/*/bim-lw/preview-shares/*",
                    "/api/collaboration/projects/*/model-uploads/*"
                ).permitAll()
                .requestMatchers(
                    "/api/core/auth/login",
                    "/api/core/auth/register",
                    "/api/core/auth/refresh",
                    "/api/core/system/health",
                    "/api/data-steward/assets/file-access/**",
                    "/api/visualization-adapter/artifact-access/**",
                    "/api/visualization-adapter/glandar/static/**",
                    "/api/visualization-adapter/viewer-assets/**",
                    "/api/collaboration/auth/exchange",
                    "/api/collaboration/auth/password-login",
                    "/api/collaboration/auth/csrf:bootstrap",
                    "/api/collaboration/auth/logout",
                    "/api/collaboration/auth/web-invitations/preview",
                    "/api/collaboration/auth/web-invitations/activate",
                    "/api/collaboration/auth/wechat/code-exchange",
                    "/api/collaboration/auth/wecom/start",
                    "/api/collaboration/auth/wecom/callback",
                    "/api/collaboration/me/projects",
                    "/api/collaboration/me/workspace-capabilities",
                    "/api/collaboration/temporary-workspaces",
                    "/api/collaboration/temporary-workspaces/**",
                    "/api/collaboration/projects/*:enter",
                    "/api/collaboration/projects/*/context",
                    "/api/collaboration/projects/*/engineering-tree",
                    "/api/collaboration/projects/*/invitations",
                    "/api/collaboration/projects/*/members",
                    "/api/collaboration/projects/*/members/**",
                    "/api/collaboration/projects/*/roles",
                    "/api/collaboration/projects/*/roles/**",
                    "/api/collaboration/projects/*/units",
                    "/api/collaboration/projects/*/units/**",
                    "/api/collaboration/projects/*/web-invitations",
                    "/api/collaboration/projects/*/web-invitations/**",
                    "/api/collaboration/projects/*/viewer-sessions",
                    "/api/collaboration/viewer-assets/**",
                    "/actuator/health",
                    "/swagger-ui.html",
                    "/swagger-ui/**",
                    "/v3/api-docs/**"
                ).permitAll()
                .anyRequest().authenticated()
            )
            .exceptionHandling(exception -> exception
                .authenticationEntryPoint((request, response, authException) ->
                    writeError(response, HttpStatus.UNAUTHORIZED, "CORE_AUTH_UNAUTHORIZED", "请先登录"))
                .accessDeniedHandler((request, response, accessDeniedException) ->
                    writeError(response, HttpStatus.FORBIDDEN, "CORE_AUTH_FORBIDDEN", "当前账号无权访问该资源"))
            )
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        if (agentApiKeyFilter != null) {
            http.addFilterBefore(agentApiKeyFilter, JwtAuthenticationFilter.class);
        }
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration publicFileShare = new CorsConfiguration();
        publicFileShare.setAllowedOrigins(List.of("https://download.zhuoyusmart.top"));
        publicFileShare.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        publicFileShare.setAllowedHeaders(List.of(
            "Accept", "Content-Type", "Idempotency-Key"
        ));
        publicFileShare.setExposedHeaders(List.of(
            "X-Trace-Id", "Accept-Ranges", "Content-Length", "Content-Range"
        ));
        publicFileShare.setMaxAge(300L);
        CorsConfiguration viewer = new CorsConfiguration();
        String resourceOrigins = configuredBimLwResourceAllowedOrigins.isBlank()
            ? configuredBimLwViewerOrigin : configuredBimLwResourceAllowedOrigins;
        viewer.setAllowedOrigins(java.util.Arrays.stream(resourceOrigins.split(",", -1))
            .map(SecurityConfig::requireExactViewerOrigin).distinct().toList());
        viewer.setAllowedMethods(List.of("GET", "HEAD", "OPTIONS"));
        viewer.setAllowedHeaders(List.of("Accept", "Range", "X-Zhuoyu-BIM-Viewer-Session"));
        viewer.setExposedHeaders(List.of(
            "X-Trace-Id", "Accept-Ranges", "Content-Length", "Content-Range"
        ));
        viewer.setMaxAge(300L);
        CorsConfiguration publicViewer = new CorsConfiguration();
        publicViewer.setAllowedOrigins(List.of(requireExactViewerOrigin(
            configuredBimLwPublicViewerOrigin.isBlank()
                ? configuredBimLwViewerOrigin : configuredBimLwPublicViewerOrigin)));
        publicViewer.setAllowedMethods(List.of("GET", "HEAD", "POST", "OPTIONS"));
        publicViewer.setAllowedHeaders(List.of("Accept", "Content-Type", "Range"));
        publicViewer.setExposedHeaders(List.of(
            "X-Trace-Id", "Accept-Ranges", "Content-Length", "Content-Range"
        ));
        publicViewer.setAllowCredentials(true);
        publicViewer.setMaxAge(300L);
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(corsAllowedOriginPatterns());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setExposedHeaders(List.of(
            "X-Trace-Id", "Accept-Ranges", "Content-Length", "Content-Range"
        ));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/public/file-shares/**", publicFileShare);
        source.registerCorsConfiguration("/api/public/bim-lw/**", publicViewer);
        source.registerCorsConfiguration(
            "/api/data-steward/projects/*/bim-lw/viewer-session/**", viewer);
        source.registerCorsConfiguration(
            "/api/collaboration/projects/*/bim-lw/viewer-session/**", viewer);
        source.registerCorsConfiguration(
            "/api/mobile/v1/projects/*/bim-lw/viewer-session/**", viewer);
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    private static String requireExactViewerOrigin(String value) {
        String origin = value.trim();
        java.net.URI uri = java.net.URI.create(origin);
        if (!("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
            || uri.getHost() == null || uri.getRawUserInfo() != null
            || uri.getRawQuery() != null || uri.getRawFragment() != null
            || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())
            || (uri.getPort() != -1 && (uri.getPort() < 1 || uri.getPort() > 65535))) {
            throw new IllegalArgumentException("BIM-LW CORS requires exact HTTP(S) origins");
        }
        return origin;
    }

    private List<String> corsAllowedOriginPatterns() {
        List<String> patterns = new ArrayList<>(List.of(
            "https://collab.zhuoyusmart.top",
            "http://localhost:4174",
            "http://127.0.0.1:4174",
            "http://localhost:5173",
            "http://127.0.0.1:5173",
            "http://localhost:5174",
            "http://127.0.0.1:5174",
            "http://localhost:5188",
            "http://127.0.0.1:5188",
            "http://10.*.*.*:5173",
            "http://172.*.*.*:5173",
            "http://192.168.*.*:5173",
            "http://10.*.*.*:5174",
            "http://172.*.*.*:5174",
            "http://192.168.*.*:5174",
            "http://10.*.*.*:5188",
            "http://172.*.*.*:5188",
            "http://192.168.*.*:5188"
        ));
        if (configuredCorsAllowedOrigins != null && !configuredCorsAllowedOrigins.isBlank()) {
            Arrays.stream(configuredCorsAllowedOrigins.split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .forEach(patterns::add);
        }
        return patterns;
    }

    private void writeError(HttpServletResponse response, HttpStatus status, String code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), ApiResponse.error(code, message));
    }
}
