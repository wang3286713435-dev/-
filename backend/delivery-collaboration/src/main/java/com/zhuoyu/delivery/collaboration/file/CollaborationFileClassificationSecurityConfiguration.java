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

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = "delivery.collaboration.file-classification.enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class CollaborationFileClassificationSecurityConfiguration {

    private static final String BASE =
        "/api/collaboration/projects/*/files-v2";

    @Bean(name = "collaborationFileClassificationSecurityMatcher")
    RequestMatcher collaborationFileClassificationSecurityMatcher() {
        return new OrRequestMatcher(
            new AntPathRequestMatcher(BASE + "/disciplines", "GET"),
            new AntPathRequestMatcher(BASE + "/classifications", "GET"),
            new AntPathRequestMatcher(BASE + "/classifications/filter", "GET"),
            new AntPathRequestMatcher(BASE + "/files/*/classification", "PATCH"),
            new AntPathRequestMatcher(BASE + "/files:batch-classification", "POST"),
            new AntPathRequestMatcher(BASE + "/directories/*/default-discipline", "PATCH"),
            new AntPathRequestMatcher(BASE + "/directories:preset-disciplines", "POST")
        );
    }

    @Bean
    @Order(-7)
    SecurityFilterChain collaborationFileClassificationSecurityFilterChain(
        HttpSecurity http,
        @Qualifier("collaborationFileClassificationSecurityMatcher")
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
