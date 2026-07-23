package com.zhuoyu.delivery.mobile.config;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.config.SecurityConfig;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(classes = MobileSecurityConfigurationTest.TestApplication.class)
@AutoConfigureMockMvc
class MobileSecurityConfigurationTest {

    private final MockMvc mockMvc;

    @Autowired
    MobileSecurityConfigurationTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void letsUnauthenticatedWechatExchangeReachTheMobileController() throws Exception {
        mockMvc.perform(post("/api/mobile/v1/auth/wechat/exchange"))
            .andExpect(status().isNoContent());
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({SecurityConfig.class, WechatExchangeProbeController.class})
    @ComponentScan(
        basePackages = "com.zhuoyu.delivery.mobile.config",
        useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(
            type = FilterType.REGEX,
            pattern = "com\\.zhuoyu\\.delivery\\.mobile\\.config\\.MobileSecurityConfiguration"
        )
    )
    static class TestApplication {

        @Bean
        JwtAuthenticationFilter jwtAuthenticationFilter() {
            return new JwtAuthenticationFilter(mock(JwtTokenProvider.class));
        }

        @Bean(name = "mobileAccessTokenFilter")
        Filter mobileAccessTokenFilter() {
            return (request, response, chain) -> chain.doFilter(request, response);
        }

        @Bean(name = "agentApiKeyFilter")
        Filter agentApiKeyFilter() {
            return (request, response, chain) -> chain.doFilter(request, response);
        }
    }

    @RestController
    static class WechatExchangeProbeController {

        @PostMapping("/api/mobile/v1/auth/wechat/exchange")
        ResponseEntity<Void> exchange() {
            return ResponseEntity.noContent().build();
        }
    }
}
