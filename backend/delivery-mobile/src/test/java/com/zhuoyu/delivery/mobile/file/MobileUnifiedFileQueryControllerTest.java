package com.zhuoyu.delivery.mobile.file;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MobileUnifiedFileQueryControllerTest {

    private MobileFeatureGate features;
    private MobilePrincipalAccessor principals;
    private MobileUnifiedFileQueryService service;
    private CurrentMobileSession current;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        features = mock(MobileFeatureGate.class);
        principals = mock(MobilePrincipalAccessor.class);
        service = mock(MobileUnifiedFileQueryService.class);
        current = new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L),
            new MobileSessionIdentity(9L, "wx-device-1")
        );
        when(principals.requireCurrent()).thenReturn(current);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new MobileUnifiedFileQueryController(features, principals, service)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void exposesMobileRootWithoutAWebWorkspaceHeader() throws Exception {
        when(service.root(current, 503L, 50, "opaque-cursor")).thenReturn(
            page("ldh_root_opaque", "next-opaque-cursor")
        );

        mockMvc.perform(get("/api/mobile/v1/projects/503/files-v2/root")
                .queryParam("cursor", "opaque-cursor"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.projectId").value("503"))
            .andExpect(jsonPath("$.data.directoryId").value("ldh_root_opaque"))
            .andExpect(jsonPath("$.data.nextCursor").value("next-opaque-cursor"));

        verify(features).requireMobile();
        verify(principals).requireCurrent();
        verify(service).root(current, 503L, 50, "opaque-cursor");
    }

    @Test
    void exposesEntriesSearchAndDetailWithOpaqueHandles() throws Exception {
        when(service.entries(current, 503L, "ldh_dir_opaque", 25, "cursor-1"))
            .thenReturn(page("ldh_dir_opaque", null));
        when(service.search(
            current,
            503L,
            "结构",
            FileSearchScope.DESCENDANTS,
            "ldh_dir_opaque",
            25,
            "cursor-2"
        )).thenReturn(page("ldh_dir_opaque", null));
        when(service.detail(current, 503L, "lfh_file_opaque")).thenReturn(
            new UnifiedFileDtos.FileDetail(
                null,
                "结构模型.rvt",
                "rvt",
                "application/octet-stream",
                "MODEL",
                4096L,
                2,
                "V2",
                "STRUCTURE",
                null,
                "2026-07-24T00:00:00Z",
                "2026-07-24T00:10:00Z",
                "张工",
                "李工",
                "项目根目录 / 标准层",
                "AVAILABLE",
                "READY"
            )
        );

        mockMvc.perform(get(
                "/api/mobile/v1/projects/503/files-v2/directories/ldh_dir_opaque/entries"
            )
                .queryParam("limit", "25")
                .queryParam("cursor", "cursor-1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.directoryId").value("ldh_dir_opaque"));

        mockMvc.perform(get("/api/mobile/v1/projects/503/files-v2/search")
                .queryParam("q", "结构")
                .queryParam("scope", "DESCENDANTS")
                .queryParam("directoryId", "ldh_dir_opaque")
                .queryParam("limit", "25")
                .queryParam("cursor", "cursor-2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.projectId").value("503"));

        mockMvc.perform(get(
                "/api/mobile/v1/projects/503/files-v2/files/lfh_file_opaque"
            ))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.name").value("结构模型.rvt"))
            .andExpect(jsonPath("$.data.storageUri").doesNotExist())
            .andExpect(jsonPath("$.data.bucket").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        verify(service).entries(current, 503L, "ldh_dir_opaque", 25, "cursor-1");
        verify(service).search(
            current,
            503L,
            "结构",
            FileSearchScope.DESCENDANTS,
            "ldh_dir_opaque",
            25,
            "cursor-2"
        );
        verify(service).detail(current, 503L, "lfh_file_opaque");
    }

    private UnifiedFileDtos.BrowserPage page(String directoryId, String nextCursor) {
        return new UnifiedFileDtos.BrowserPage(
            "503",
            directoryId,
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    directoryId, null, null, null, null, null, null, null
                ),
                "DIRECTORY",
                "ACTIVE",
                "NOT_APPLICABLE",
                java.util.Set.of(),
                7L
            ),
            FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(new UnifiedFileDtos.Breadcrumb(directoryId, "当前目录")),
            List.of(),
            nextCursor,
            nextCursor != null,
            3L
        );
    }
}
