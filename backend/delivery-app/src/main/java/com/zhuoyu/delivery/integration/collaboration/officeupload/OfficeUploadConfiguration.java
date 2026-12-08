package com.zhuoyu.delivery.integration.collaboration.officeupload;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileCommandGateway;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = OfficeUploadConfiguration.ENABLED, havingValue = "true")
class OfficeUploadConfiguration {

    static final String ENABLED = "delivery.collaboration.office-upload.enabled";

    @Bean
    OfficeUploadService officeUploadService(BoundWorkspaceIdentityProvider identity,
        WorkspaceAccessService workspace, UnifiedFileCommandGateway files, ObjectMapper json, Clock clock) {
        return new OfficeUploadService(identity, workspace, files, json, clock);
    }

    @Bean
    @Order(-2)
    SecurityFilterChain officeUploadSecurityFilterChain(HttpSecurity http, CollaborationProperties properties)
        throws Exception {
        // Only these methods bypass the DataHub-token firewall. POST still requires the bound
        // Collaboration cookie and its CSRF nonce; PUT authenticates with the separate grant.
        return http.securityMatcher(new OrRequestMatcher(
                new AntPathRequestMatcher(OfficeUploadController.ISSUE, "POST"),
                new AntPathRequestMatcher(OfficeUploadController.PART, "PUT"),
                new AntPathRequestMatcher(OfficeUploadController.PART, "OPTIONS")))
            .csrf(csrf -> csrf.disable())
            .requestCache(cache -> cache.disable())
            .cors(cors -> cors.configurationSource(partCors(properties)))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
            .build();
    }

    static CorsConfigurationSource partCors(CollaborationProperties properties) {
        var site = URI.create(properties.getPublicBaseUrl());
        if (!"https".equals(site.getScheme()) || site.getHost() == null || site.getRawUserInfo() != null) {
            throw new IllegalStateException("Office upload requires the exact HTTPS Collaboration origin");
        }
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(List.of(site.getScheme() + "://" + site.getRawAuthority()));
        cors.setAllowedMethods(List.of("PUT"));
        cors.setAllowedHeaders(List.of("Content-Type", OfficeUploadController.GRANT_HEADER,
            OfficeUploadController.CHECKSUM_HEADER, OfficeUploadController.CONTENT_TYPE_HEADER));
        cors.setAllowCredentials(false);
        cors.setMaxAge(300L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(OfficeUploadController.PART, cors);
        return source;
    }
}
