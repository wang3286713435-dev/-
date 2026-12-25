package com.zhuoyu.delivery.visualization.bimlw.preview;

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
@ConditionalOnProperty(name = "delivery.bim-lw.public-viewer.enabled", havingValue = "true")
public class PublicBimLwPreviewReviewSecurityConfiguration {

    private static final String BASE = "/api/public/bim-lw/model-preview/session";

    @Bean(name = "publicBimLwPreviewReviewSecurityMatcher")
    RequestMatcher publicBimLwPreviewReviewSecurityMatcher() {
        return new OrRequestMatcher(
            new AntPathRequestMatcher(BASE + "/bootstrap", "POST"),
            new AntPathRequestMatcher(BASE + "/manifest", "GET"),
            new AntPathRequestMatcher(BASE + "/overlay/**", "GET"),
            new AntPathRequestMatcher(BASE + "/overlay/**", "PATCH"),
            new AntPathRequestMatcher(BASE + "/review/**", "GET"),
            new AntPathRequestMatcher(BASE + "/review/**", "POST"),
            new AntPathRequestMatcher(BASE + "/review/**", "DELETE")
        );
    }

    @Bean
    @Order(-5)
    SecurityFilterChain publicBimLwPreviewReviewSecurityFilterChain(
        HttpSecurity http,
        @Qualifier("publicBimLwPreviewReviewSecurityMatcher")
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
