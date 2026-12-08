package com.zhuoyu.delivery.integration.collaboration.modelevents;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = CollaborationModelActivityConfiguration.ENABLED, havingValue = "true")
class CollaborationModelActivityConfiguration {
    static final String ENABLED = "delivery.collaboration.model-activity.enabled";

    @Bean
    @Order(-3)
    SecurityFilterChain collaborationModelActivitySecurity(HttpSecurity http) throws Exception {
        return http.securityMatcher(new AntPathRequestMatcher(CollaborationModelActivityController.PATH, "GET"))
            .cors(Customizer.withDefaults())
            .requestCache(cache -> cache.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
            .build();
    }
}
