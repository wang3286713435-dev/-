package com.zhuoyu.delivery.collaboration.file;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Lets the collaboration preview-intent routes reach their cookie/CSRF,
 * workspace, membership and BIM permission guards without requiring a DataHub
 * bearer token. No adjacent collaboration route is matched here.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = "delivery.bim-lw.viewer.enabled",
    havingValue = "true"
)
public class BimLwV2FileModelPreviewSecurityConfiguration {

    private static final String FILE =
        "/api/collaboration/projects/*/files-v2/files/*";
    private static final String DASHBOARD =
        "/api/collaboration/projects/*/bim-lw/dashboard";

    @Bean(name = "collaborationFileModelPreviewSecurityMatcher")
    RequestMatcher collaborationFileModelPreviewSecurityMatcher() {
        return new OrRequestMatcher(
            new AntPathRequestMatcher(FILE + ":open-model-preview", "POST"),
            new AntPathRequestMatcher(FILE + "/model-preview-status", "GET"),
            new AntPathRequestMatcher(FILE + ":retry-model-preview", "POST"),
            new AntPathRequestMatcher(FILE + ":prioritize-model-preview", "POST"),
            new AntPathRequestMatcher(DASHBOARD, "GET"),
            new AntPathRequestMatcher(
                "/api/collaboration/projects/*/bim-lw/automation-policy",
                "PATCH"
            )
        );
    }

    @Bean
    @Order(-1)
    SecurityFilterChain collaborationFileModelPreviewSecurityFilterChain(
        HttpSecurity http,
        @Qualifier("collaborationFileModelPreviewSecurityMatcher")
        RequestMatcher matcher
    ) throws Exception {
        return http
            .securityMatcher(matcher)
            .csrf(csrf -> csrf.disable())
            .cors(Customizer.withDefaults())
            .sessionManagement(session -> session.sessionCreationPolicy(
                SessionCreationPolicy.STATELESS
            ))
            .authorizeHttpRequests(authorize -> authorize
                .anyRequest().permitAll()
            )
            .build();
    }
}
