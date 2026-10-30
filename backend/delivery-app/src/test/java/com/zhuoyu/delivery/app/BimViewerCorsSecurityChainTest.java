package com.zhuoyu.delivery.app;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.model.CollaborationBimLwV2ViewerController;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.config.SecurityConfig;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.datasteward.asset.agent.AgentApiKeyFilter;
import com.zhuoyu.delivery.mobile.security.MobileAccessTokenFilter;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = CollaborationBimLwV2ViewerController.class,
    properties = {
        "delivery.bim-lw.viewer.enabled=true",
        "delivery.bim-lw.viewer.origin=https://collab.zhuoyusmart.top",
        "delivery.bim-lw.viewer.resource-allowed-origins=https://viewer.zhuoyusmart.top,https://collab.zhuoyusmart.top",
        "delivery.bim-lw.public-viewer.origin=https://collab.zhuoyusmart.top"
    },
    excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
        classes = {AgentApiKeyFilter.class, MobileAccessTokenFilter.class}))
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, CollaborationOriginGuard.class,
    CollaborationProperties.class, CollaborationMessagingProperties.class,
    GlobalExceptionHandler.class, BimViewerCorsSecurityChainTest.FilterConfig.class})
class BimViewerCorsSecurityChainTest {

    private static final String ORIGIN = "https://viewer.zhuoyusmart.top";
    private static final String PATH = "/api/collaboration/projects/505/bim-lw/viewer-session/artifacts";
    @Autowired private MockMvc mvc;
    @MockBean private BimLwV2ViewerAccessService viewer;
    @MockBean private WorkspaceAccessService workspaces;
    @MockBean private JwtTokenProvider jwtTokenProvider;
    @MockBean private WebSessionStore webSessions;
    @MockBean private UserAccountRepository users;

    @Test
    void exactOriginsPassPreflightWithoutCookieCredentials() throws Exception {
        for (String origin : new String[] {ORIGIN, "https://collab.zhuoyusmart.top"}) {
            mvc.perform(options(PATH).header("Origin", origin)
                    .header("Access-Control-Request-Method", "GET")
                    .header("Access-Control-Request-Headers", "X-Zhuoyu-BIM-Viewer-Session,Range"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", origin))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        }
    }

    @Test
    void missingSessionStillFailsAfterSuccessfulCors() throws Exception {
        // Preserve the existing generic missing-header error mapping; CORS must not grant access.
        mvc.perform(get(PATH).header("Origin", ORIGIN))
            .andExpect(status().is5xxServerError())
            .andExpect(header().string("Access-Control-Allow-Origin", ORIGIN));
    }

    @Test
    void expiredSessionWrongProjectAndRevisionDriftStillFailClosed() throws Exception {
        for (HttpStatus rejection : new HttpStatus[] {
            HttpStatus.GONE, HttpStatus.FORBIDDEN, HttpStatus.CONFLICT
        }) {
            doThrow(new BusinessException("BIM_LW_VIEWER_SESSION_INVALID", "denied", rejection))
                .when(viewer).catalogWithViewerSession(anyLong(), anyString(), any());
            mvc.perform(get(PATH).header("Origin", ORIGIN)
                    .header("X-Zhuoyu-BIM-Viewer-Session", "isolated-invalid-session"))
                .andExpect(status().is(rejection.value()))
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        }
    }

    @Test
    void maliciousOriginStillRejectedBeforeController() throws Exception {
        mvc.perform(options(PATH).header("Origin", ORIGIN + ".evil.example")
                .header("Access-Control-Request-Method", "GET"))
            .andExpect(status().isForbidden())
            .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FilterConfig {
        @Bean(name = "agentApiKeyFilter")
        Filter agentApiKeyFilter() {
            return (request, response, chain) -> chain.doFilter(request, response);
        }
    }
}
