package com.zhuoyu.delivery.app;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.config.SecurityConfig;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.datasteward.asset.agent.AgentApiKeyFilter;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareApplicationService;
import com.zhuoyu.delivery.datasteward.filedelivery.PublicFileShareController;
import com.zhuoyu.delivery.mobile.security.MobileAccessTokenFilter;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(
    controllers = PublicFileShareController.class,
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
    PublicFileShareCorsSecurityChainTest.PassThroughFilterConfig.class
})
class PublicFileShareCorsSecurityChainTest {

    private static final String DOWNLOAD_ORIGIN = "https://download.zhuoyusmart.top";
    private static final String ACCESS_PATH =
        "/api/public/file-shares/opaque-token/access-sessions";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private FileShareApplicationService shares;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private WebSessionStore webSessionStore;

    @MockBean
    private UserAccountRepository userAccountRepository;

    @Test
    void exactDownloadOriginPreflightAndPostReachThePublicBusinessRoute() throws Exception {
        when(shares.access(anyString(), anyString(), anyString())).thenReturn(
            new FileDeliveryDtos.ShareAccessSession(
                "short-access-session", "opaque-share", "交付文件.pdf", 1024L,
                "application/pdf", "2026-08-18T10:10:00Z"
            )
        );

        mockMvc.perform(options(ACCESS_PATH)
                .header(HttpHeaders.ORIGIN, DOWNLOAD_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type"))
            .andExpect(status().isOk())
            .andExpect(header().string(
                HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, DOWNLOAD_ORIGIN
            ))
            .andExpect(header().string(
                HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, "GET,POST,OPTIONS"
            ));

        mockMvc.perform(post(ACCESS_PATH)
                .header(HttpHeaders.ORIGIN, DOWNLOAD_ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"extractCode\":\"123456\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string(
                HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, DOWNLOAD_ORIGIN
            ))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.data.accessSessionId").value("short-access-session"));

        verify(shares).access(anyString(), anyString(), anyString());
    }

    @Test
    void lookalikeOriginAndPrivateApiPreflightRemainClosed() throws Exception {
        mockMvc.perform(options(ACCESS_PATH)
                .header(HttpHeaders.ORIGIN, "https://download.zhuoyusmart.top.evil.example")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
            .andExpect(status().isForbidden())
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));

        mockMvc.perform(options(
                "/api/mobile/v1/projects/503/files-v2/files/opaque-file/shares:resolve"
            )
                .header(HttpHeaders.ORIGIN, DOWNLOAD_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
            .andExpect(status().isForbidden())
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void publicBusinessRejectionKeepsExactCorsAndNoStoreHeaders() throws Exception {
        when(shares.access(anyString(), anyString(), anyString())).thenThrow(
            new BusinessException(
                "FILE_SHARE_ACCESS_CODE_INVALID",
                "提取码不正确",
                HttpStatus.UNAUTHORIZED
            )
        );

        mockMvc.perform(post(ACCESS_PATH)
                .header(HttpHeaders.ORIGIN, DOWNLOAD_ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"extractCode\":\"654321\"}"))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string(
                HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, DOWNLOAD_ORIGIN
            ))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL,
                org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.code").value("FILE_SHARE_ACCESS_CODE_INVALID"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PassThroughFilterConfig {

        @Bean(name = "agentApiKeyFilter")
        Filter agentApiKeyFilter() {
            return (request, response, chain) -> chain.doFilter(request, response);
        }
    }
}
