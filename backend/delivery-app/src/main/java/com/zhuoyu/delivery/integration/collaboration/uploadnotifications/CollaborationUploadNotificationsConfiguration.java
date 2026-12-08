package com.zhuoyu.delivery.integration.collaboration.uploadnotifications;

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

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = CollaborationUploadNotificationsConfiguration.ENABLED, havingValue = "true")
class CollaborationUploadNotificationsConfiguration {
    static final String ENABLED = "delivery.collaboration.upload-notifications.enabled";

    @Bean
    @Order(-3)
    SecurityFilterChain collaborationUploadNotificationsSecurityFilterChain(HttpSecurity http) throws Exception {
        return http.securityMatcher(new OrRequestMatcher(
                new AntPathRequestMatcher(CollaborationUploadNotificationsController.BASE, "GET"),
                new AntPathRequestMatcher(CollaborationUploadNotificationsController.UNREAD, "GET"),
                new AntPathRequestMatcher(CollaborationUploadNotificationsController.READ, "PATCH")))
            .csrf(csrf -> csrf.disable())
            .cors(Customizer.withDefaults())
            .requestCache(cache -> cache.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
            .build();
    }
}
