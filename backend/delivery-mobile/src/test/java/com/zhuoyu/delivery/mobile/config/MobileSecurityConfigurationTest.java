package com.zhuoyu.delivery.mobile.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.config.SecurityConfig;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

@SpringBootTest(classes = MobileSecurityConfigurationTest.TestApplication.class)
@AutoConfigureMockMvc
class MobileSecurityConfigurationTest {

    private final MockMvc mockMvc;
    private final ApplicationContext applicationContext;

    @Autowired
    MobileSecurityConfigurationTest(MockMvc mockMvc, ApplicationContext applicationContext) {
        this.mockMvc = mockMvc;
        this.applicationContext = applicationContext;
    }

    @Test
    void letsUnauthenticatedWechatExchangeReachTheMobileController() throws Exception {
        mockMvc.perform(post("/api/mobile/v1/auth/wechat/exchange"))
            .andExpect(status().isNoContent());
    }

    @Test
    void letsOnlyTheExactUnauthenticatedPasswordLoginPostReachTheController() throws Exception {
        mockMvc.perform(post("/api/mobile/v1/auth/password-login"))
            .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/mobile/v1/auth/password-login"))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/mobile/v1/auth/password-login/other"))
            .andExpect(status().isForbidden());
    }

    @Test
    void rejectsUnauthenticatedUnifiedFileQueries() throws Exception {
        mockMvc.perform(get("/api/mobile/v1/projects/503/files-v2/root"))
            .andExpect(status().isForbidden());
    }

    @Test
    void rejectsUnauthenticatedMobileFileTicketContent() throws Exception {
        mockMvc.perform(get("/api/mobile/v1/file-content/opaque-ticket"))
            .andExpect(status().isForbidden());
    }

    @Test
    void letsOnlyViewerSessionReadsReachTheControllerWithoutMobileBearer() throws Exception {
        mockMvc.perform(get("/api/mobile/v1/projects/503/bim-lw/viewer-session/artifacts"))
            .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/mobile/v1/projects/503/bim-lw/viewer-session/components"))
            .andExpect(status().isNoContent());
        mockMvc.perform(get(
            "/api/mobile/v1/projects/503/bim-lw/viewer-session/artifacts/opaque-artifact/content"
        )).andExpect(status().isNoContent());
        mockMvc.perform(head(
            "/api/mobile/v1/projects/503/bim-lw/viewer-session/artifacts/opaque-artifact/content"
        )).andExpect(status().isNoContent());

        mockMvc.perform(get("/api/mobile/v1/projects/503/bim-lw/ready-models"))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/mobile/v1/projects/503/bim-lw/viewer-launches:exchange"))
            .andExpect(status().isForbidden());
    }

    @Test
    void disablesServletAutoRegistrationForBothAuthenticationFilters() {
        assertThat(applicationContext.getBean(
            "mobileAccessTokenFilterServletRegistration",
            FilterRegistrationBean.class
        ).isEnabled()).isFalse();
        assertThat(applicationContext.getBean(
            "jwtAuthenticationFilterServletRegistration",
            FilterRegistrationBean.class
        ).isEnabled()).isFalse();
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
            return new JwtAuthenticationFilter(
                mock(JwtTokenProvider.class),
                mock(WebSessionStore.class),
                mock(UserAccountRepository.class)
            );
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

        @PostMapping("/api/mobile/v1/auth/password-login")
        ResponseEntity<Void> passwordLogin() {
            return ResponseEntity.noContent().build();
        }

        @GetMapping("/api/mobile/v1/auth/password-login")
        ResponseEntity<Void> invalidPasswordLoginMethod() {
            return ResponseEntity.noContent().build();
        }

        @PostMapping("/api/mobile/v1/auth/password-login/other")
        ResponseEntity<Void> invalidPasswordLoginRoute() {
            return ResponseEntity.noContent().build();
        }

        @GetMapping("/api/mobile/v1/projects/503/files-v2/root")
        ResponseEntity<Void> files() {
            return ResponseEntity.noContent().build();
        }

        @GetMapping("/api/mobile/v1/file-content/opaque-ticket")
        ResponseEntity<Void> fileContent() {
            return ResponseEntity.noContent().build();
        }

        @GetMapping("/api/mobile/v1/projects/503/bim-lw/viewer-session/artifacts")
        ResponseEntity<Void> viewerArtifacts() {
            return ResponseEntity.noContent().build();
        }

        @GetMapping("/api/mobile/v1/projects/503/bim-lw/viewer-session/components")
        ResponseEntity<Void> viewerComponents() {
            return ResponseEntity.noContent().build();
        }

        @GetMapping(
            "/api/mobile/v1/projects/503/bim-lw/viewer-session/artifacts/opaque-artifact/content"
        )
        ResponseEntity<Void> viewerContent() {
            return ResponseEntity.noContent().build();
        }

        @RequestMapping(
            path = "/api/mobile/v1/projects/503/bim-lw/viewer-session/artifacts/opaque-artifact/content",
            method = RequestMethod.HEAD
        )
        ResponseEntity<Void> headViewerContent() {
            return ResponseEntity.noContent().build();
        }

        @GetMapping("/api/mobile/v1/projects/503/bim-lw/ready-models")
        ResponseEntity<Void> readyModels() {
            return ResponseEntity.noContent().build();
        }

        @PostMapping("/api/mobile/v1/projects/503/bim-lw/viewer-launches:exchange")
        ResponseEntity<Void> exchangeViewerLaunch() {
            return ResponseEntity.noContent().build();
        }
    }
}
