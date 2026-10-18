package com.zhuoyu.delivery.mobile.config;

import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import jakarta.servlet.Filter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class MobileSecurityConfiguration {

    @Bean
    @Order(0)
    SecurityFilterChain mobileSecurityFilterChain(
        HttpSecurity http,
        @Qualifier("mobileAccessTokenFilter") Filter mobileAccessTokenFilter
    ) throws Exception {
        return http
            .securityMatcher("/api/mobile/v1/**")
            .csrf(csrf -> csrf.disable())
            .cors(Customizer.withDefaults())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize
                .requestMatchers(
                    HttpMethod.POST,
                    "/api/mobile/v1/auth/wechat/exchange",
                    "/api/mobile/v1/auth/password-login",
                    "/api/mobile/v1/auth/refresh",
                    "/api/mobile/v1/registrations"
                ).permitAll()
                .requestMatchers(HttpMethod.GET, "/api/mobile/v1/registrations/me").permitAll()
                .requestMatchers(
                    HttpMethod.GET,
                    "/api/mobile/v1/projects/*/bim-lw/viewer-session/artifacts",
                    "/api/mobile/v1/projects/*/bim-lw/viewer-session/components",
                    "/api/mobile/v1/projects/*/bim-lw/viewer-session/artifacts/*/content"
                ).permitAll()
                .requestMatchers(
                    HttpMethod.HEAD,
                    "/api/mobile/v1/projects/*/bim-lw/viewer-session/artifacts/*/content"
                ).permitAll()
                .anyRequest().hasRole("MOBILE_USER")
            )
            .addFilterBefore(mobileAccessTokenFilter, UsernamePasswordAuthenticationFilter.class)
            .build();
    }

    @Bean
    FilterRegistrationBean<Filter> mobileAccessTokenFilterServletRegistration(
        @Qualifier("mobileAccessTokenFilter") Filter mobileAccessTokenFilter
    ) {
        var registration = new FilterRegistrationBean<>(mobileAccessTokenFilter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    FilterRegistrationBean<JwtAuthenticationFilter> jwtAuthenticationFilterServletRegistration(
        JwtAuthenticationFilter jwtAuthenticationFilter
    ) {
        var registration = new FilterRegistrationBean<>(jwtAuthenticationFilter);
        registration.setEnabled(false);
        return registration;
    }
}
