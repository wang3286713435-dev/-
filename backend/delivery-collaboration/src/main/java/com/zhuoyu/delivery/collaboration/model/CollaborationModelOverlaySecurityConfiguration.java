package com.zhuoyu.delivery.collaboration.model;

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

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = "delivery.collaboration.model-overlay.enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class CollaborationModelOverlaySecurityConfiguration {

    private static final String BASE =
        "/api/collaboration/projects/*/overlays";

    @Bean(name = "collaborationModelOverlaySecurityMatcher")
    RequestMatcher collaborationModelOverlaySecurityMatcher() {
        return new OrRequestMatcher(
            new AntPathRequestMatcher(BASE, "GET"),
            new AntPathRequestMatcher(BASE, "POST"),
            new AntPathRequestMatcher(BASE + "/candidates", "GET"),
            new AntPathRequestMatcher(BASE + "/jobs", "GET"),
            new AntPathRequestMatcher(BASE + "/jobs", "POST"),
            new AntPathRequestMatcher(BASE + "/jobs/*", "POST"),
            new AntPathRequestMatcher(BASE + "/jobs/*", "DELETE"),
            new AntPathRequestMatcher(BASE + "/*", "GET"),
            new AntPathRequestMatcher(BASE + "/*", "POST"),
            new AntPathRequestMatcher(BASE + "/*", "DELETE"),
            new AntPathRequestMatcher(BASE + "/*/members/*/alignment", "PATCH")
        );
    }

    @Bean
    @Order(-6)
    SecurityFilterChain collaborationModelOverlaySecurityFilterChain(
        HttpSecurity http,
        @Qualifier("collaborationModelOverlaySecurityMatcher")
        RequestMatcher matcher
    ) throws Exception {
        return http
            .securityMatcher(matcher)
            .csrf(csrf -> csrf.disable())
            .cors(Customizer.withDefaults())
            .requestCache(cache -> cache.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(
                SessionCreationPolicy.STATELESS
            ))
            .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
            .build();
    }
}
