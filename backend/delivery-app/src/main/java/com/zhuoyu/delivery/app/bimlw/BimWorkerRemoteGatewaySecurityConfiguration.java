package com.zhuoyu.delivery.app.bimlw;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerRemoteGatewayRoutes;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerNodeCertificateRepository;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerNodeCertificateRepository;
import jakarta.servlet.Filter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/** Independent fail-closed security chain for the remote worker gateway. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = "delivery.bim-lw.remote-gateway.enabled",
    havingValue = "true"
)
public class BimWorkerRemoteGatewaySecurityConfiguration {

    @Bean
    BimWorkerNodeCertificateRepository bimWorkerNodeCertificateRepository(
        NamedParameterJdbcTemplate jdbc
    ) {
        return new JdbcBimWorkerNodeCertificateRepository(jdbc);
    }

    @Bean
    BimWorkerRemoteGatewayCertificateFilter
        bimWorkerRemoteGatewayCertificateFilter(
            BimWorkerNodeCertificateRepository certificates,
            ObjectMapper objectMapper
        ) {
        return new BimWorkerRemoteGatewayCertificateFilter(
            certificates,
            objectMapper
        );
    }

    @Bean
    @Order(-20)
    SecurityFilterChain remoteBimWorkerSecurityFilterChain(
        HttpSecurity http,
        BimWorkerRemoteGatewayCertificateFilter certificateFilter
    ) throws Exception {
        return http
            .securityMatcher(
                BimWorkerRemoteGatewayRoutes.BASE,
                BimWorkerRemoteGatewayRoutes.BASE + "/**"
            )
            .csrf(csrf -> csrf.disable())
            .cors(cors -> cors.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(
                SessionCreationPolicy.STATELESS
            ))
            .authorizeHttpRequests(authorize -> authorize
                .anyRequest().hasRole("BIM_WORKER_REMOTE")
            )
            .exceptionHandling(exceptions -> exceptions
                .authenticationEntryPoint((request, response, failure) ->
                    certificateFilter.rejectMissingAuthentication(response)
                )
                .accessDeniedHandler((request, response, failure) ->
                    certificateFilter.rejectMissingAuthentication(response)
                )
            )
            .addFilterBefore(
                certificateFilter,
                UsernamePasswordAuthenticationFilter.class
            )
            .build();
    }

    @Bean
    @Order(-19)
    @Profile("bim-worker-gateway")
    SecurityFilterChain remoteBimWorkerDenyAllOtherRequests(
        HttpSecurity http
    ) throws Exception {
        return http
            .securityMatcher("/**")
            .csrf(csrf -> csrf.disable())
            .cors(cors -> cors.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(
                SessionCreationPolicy.STATELESS
            ))
            .authorizeHttpRequests(authorize -> authorize
                .anyRequest().denyAll()
            )
            .build();
    }

    @Bean
    FilterRegistrationBean<Filter>
        bimWorkerRemoteCertificateFilterServletRegistration(
            BimWorkerRemoteGatewayCertificateFilter certificateFilter
        ) {
        FilterRegistrationBean<Filter> registration =
            new FilterRegistrationBean<>(certificateFilter);
        registration.setEnabled(false);
        return registration;
    }
}
