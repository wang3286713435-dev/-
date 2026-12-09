package com.zhuoyu.delivery.app;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.file.CollaborationRelatedFilesController;
import com.zhuoyu.delivery.collaboration.file.CollaborationRelatedFilesService;
import com.zhuoyu.delivery.collaboration.file.CurrentNasFileContentController;
import com.zhuoyu.delivery.collaboration.file.CurrentNasFileContentGateway;
import com.zhuoyu.delivery.collaboration.file.RelatedFilesGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessController;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessService;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryService;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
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
import java.util.List;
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

/**
 * Verifies that collaboration files-v2 endpoints (related-files, nas-preview/download,
 * and office preview retry) bypass the DataHub JWT chain and reach their collaboration
 * controllers/guards when invoked with collaboration workspace session headers.
 */
@WebMvcTest(
    controllers = {
        UnifiedFileAccessController.class,
        CurrentNasFileContentController.class,
        CollaborationRelatedFilesController.class
    },
    properties = {
        "delivery.collaboration.asset-share-enabled=true"
    },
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
    CollaborationFilesV2SecurityChainTest.PassThroughFilterConfig.class
})
class CollaborationFilesV2SecurityChainTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UnifiedFileAccessService accessService;

    @MockBean
    private UnifiedFileQueryService queryService;

    @MockBean
    private CurrentNasFileContentGateway nasGateway;

    @MockBean
    private CollaborationRelatedFilesService relatedFilesService;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private WebSessionStore webSessionStore;

    @MockBean
    private UserAccountRepository userAccountRepository;

    @Test
    void relatedFilesRoutesBypassDataHubBearerAuthAndReachController() throws Exception {
        when(relatedFilesService.list(eq(503L), any(), eq("lfh_1"), anyInt(), any()))
            .thenReturn(new RelatedFilesGateway.RelatedFilesPage(true, List.of(), null));
        doNothing().when(relatedFilesService).add(503L, "ws-token", "lfh_1", "lfh_2");
        doNothing().when(relatedFilesService).remove(503L, "ws-token", "lfh_1", "lfh_2");

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/files/lfh_1/related-files")
                .header("X-Collaboration-Session", "ws-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.editable").value(true));

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/files/lfh_1/related-files/lfh_2/add")
                .header("X-Collaboration-Session", "ws-token"))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/files/lfh_1/related-files/lfh_2/remove")
                .header("X-Collaboration-Session", "ws-token"))
            .andExpect(status().isOk());
    }

    @Test
    void nasPreviewAndDownloadRoutesBypassDataHubBearerAuthAndReachController() throws Exception {
        when(queryService.detail(503L, "ws-token", "lfh_nas"))
            .thenThrow(new BusinessException("FILE_RESOURCE_NOT_FOUND", "not found", HttpStatus.NOT_FOUND));

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/files/lfh_nas/nas-preview")
                .header("X-Collaboration-Session", "ws-token"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("FILE_RESOURCE_NOT_FOUND"));

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/files/lfh_nas/nas-download")
                .header("X-Collaboration-Session", "ws-token"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("FILE_RESOURCE_NOT_FOUND"));
    }

    @Test
    void officePreviewRetryRouteBypassesDataHubBearerAuthAndReachesController() throws Exception {
        doNothing().when(accessService).retryOfficePreview(503L, "lfh_1", "lrh_1", "ws-token");

        mockMvc.perform(post("/api/collaboration/projects/503/files-v2/files/lfh_1/revisions/lrh_1/preview-tasks:retry")
                .header("X-Collaboration-Session", "ws-token"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.code").value("OK"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PassThroughFilterConfig {

        @Bean(name = "agentApiKeyFilter")
        Filter agentApiKeyFilter() {
            return (request, response, chain) -> chain.doFilter(request, response);
        }
    }
}
