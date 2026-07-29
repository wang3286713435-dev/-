package com.zhuoyu.delivery.app;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthController;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationLaunchExchangeService;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.config.SecurityConfig;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.datasteward.asset.agent.AgentApiKeyFilter;
import com.zhuoyu.delivery.mobile.security.MobileAccessTokenFilter;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(
    controllers = CollaborationWebAuthController.class,
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.ASSIGNABLE_TYPE,
        classes = {AgentApiKeyFilter.class, MobileAccessTokenFilter.class}
    )
)
@Import({
    SecurityConfig.class,
    JwtAuthenticationFilter.class,
    CollaborationOriginGuard.class,
    CollaborationProperties.class,
    CollaborationMessagingProperties.class,
    GlobalExceptionHandler.class,
    CollaborationCookieOnlySecurityChainTest.PassThroughFilterConfig.class
})
class CollaborationCookieOnlySecurityChainTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private CollaborationWebAuthService webAuthService;

    @MockBean
    private CollaborationLaunchExchangeService launchExchangeService;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private WebSessionStore webSessionStore;

    @MockBean
    private UserAccountRepository userAccountRepository;

    @Test
    void csrfBootstrapReachesCookieAuthenticationWithoutADataHubBearerToken() throws Exception {
        when(webAuthService.bootstrapCsrf("expired-lobby-cookie"))
            .thenThrow(new BusinessException(
                "COLLABORATION_LOBBY_SESSION_INVALID",
                "登录状态无效或已过期",
                HttpStatus.UNAUTHORIZED
            ));

        mockMvc.perform(post("/api/collaboration/auth/csrf:bootstrap")
                .header("Origin", "https://collab.zhuoyusmart.top")
                .cookie(new Cookie(
                    CollaborationWebAuthController.LOBBY_COOKIE,
                    "expired-lobby-cookie"
                )))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("COLLABORATION_LOBBY_SESSION_INVALID"));
    }

    @Test
    void launchExchangeReachesItsOriginGuardAndBusinessServiceWithoutADataHubBearerToken() throws Exception {
        when(launchExchangeService.exchange("one-time-launch-ticket")).thenReturn(
            new CollaborationWebAuthDtos.IssuedLaunchExchange(
                "lobby-cookie-secret",
                new CollaborationWebAuthDtos.LaunchExchangeSession(
                    503L,
                    "C塔项目",
                    "PROJECT_OWNER",
                    "项目负责人",
                    "/p/503/overview",
                    Instant.parse("2026-07-28T08:00:00Z"),
                    "csrf-launch-a",
                    Instant.parse("2026-07-28T06:10:00Z")
                ),
                Duration.ofHours(2)
            )
        );

        mockMvc.perform(post("/api/collaboration/auth/exchange")
                .header("Origin", "https://collab.zhuoyusmart.top")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"launchId\":\"one-time-launch-ticket\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.sessionToken").doesNotExist());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PassThroughFilterConfig {

        @Bean(name = "agentApiKeyFilter")
        Filter agentApiKeyFilter() {
            return (request, response, chain) -> chain.doFilter(request, response);
        }
    }
}
