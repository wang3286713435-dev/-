package com.zhuoyu.delivery.collaboration.file;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.util.List;
import java.util.Set;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class UnifiedFileQueryControllerTest {

    private UnifiedFileQueryService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(UnifiedFileQueryService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new UnifiedFileQueryController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void rootUsesWorkspaceHeaderAndReturnsNoStoreCursorPage() throws Exception {
        when(service.root(503L, "workspace-token", 50, null)).thenReturn(
            new UnifiedFileDtos.BrowserPage(
                "503",
                "ldh_root",
                directoryAccess("ldh_root"),
                FileDirectoryIdentityMode.LEGACY_HYBRID,
                List.of(new UnifiedFileDtos.Breadcrumb("ldh_root", "启航华居项目")),
                List.of(),
                "cursor-next",
                true,
                72L
            )
        );

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/root")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.projectId").value("503"))
            .andExpect(jsonPath("$.data.directoryId").value("ldh_root"))
            .andExpect(jsonPath("$.data.currentDirectoryAccess.rowVersion").value(7))
            .andExpect(jsonPath("$.data.identityMode").value("LEGACY_HYBRID"))
            .andExpect(jsonPath("$.data.nextCursor").value("cursor-next"))
            .andExpect(jsonPath("$.data.hasMore").value(true))
            .andExpect(jsonPath("$.data.total").value(72));

        verify(service).root(503L, "workspace-token", 50, null);
    }

    @Test
    void directoryEntriesKeepOpaqueDirectoryHandleAndServerCursor() throws Exception {
        when(service.entries(503L, "workspace-token", "ldh_floor", 25, "cursor-1")).thenReturn(
            new UnifiedFileDtos.BrowserPage(
                "503",
                "ldh_floor",
                directoryAccess("ldh_floor"),
                FileDirectoryIdentityMode.LEGACY_HYBRID,
                List.of(
                    new UnifiedFileDtos.Breadcrumb("ldh_root", "启航华居项目"),
                    new UnifiedFileDtos.Breadcrumb("ldh_floor", "标准层")
                ),
                List.of(),
                null,
                false,
                3L
            )
        );

        mockMvc.perform(get(
                "/api/collaboration/projects/503/files-v2/directories/ldh_floor/entries"
            )
                .header("X-Collaboration-Session", "workspace-token")
                .queryParam("limit", "25")
                .queryParam("cursor", "cursor-1"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.directoryId").value("ldh_floor"))
            .andExpect(jsonPath("$.data.breadcrumbs[1].name").value("标准层"))
            .andExpect(jsonPath("$.data.hasMore").value(false))
            .andExpect(jsonPath("$.data.total").value(3));

        verify(service).entries(503L, "workspace-token", "ldh_floor", 25, "cursor-1");
    }

    @Test
    void searchPreservesScopeDirectoryAndOpaqueCursor() throws Exception {
        when(service.search(
            503L,
            "workspace-token",
            "结构",
            FileSearchScope.DESCENDANTS,
            "ldh_floor",
            100,
            "cursor-2"
        )).thenReturn(new UnifiedFileDtos.BrowserPage(
            "503",
            "ldh_floor",
            directoryAccess("ldh_floor"),
            FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(new UnifiedFileDtos.Breadcrumb("ldh_root", "启航华居项目")),
            List.of(),
            null,
            false,
            8L
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/files-v2/search")
                .header("X-Collaboration-Session", "workspace-token")
                .queryParam("q", "结构")
                .queryParam("scope", "DESCENDANTS")
                .queryParam("directoryId", "ldh_floor")
                .queryParam("limit", "100")
                .queryParam("cursor", "cursor-2"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.projectId").value("503"))
            .andExpect(jsonPath("$.data.directoryId").value("ldh_floor"))
            .andExpect(jsonPath("$.data.total").value(8));

        verify(service).search(
            503L,
            "workspace-token",
            "结构",
            FileSearchScope.DESCENDANTS,
            "ldh_floor",
            100,
            "cursor-2"
        );
    }

    @Test
    void fileDetailReturnsTypedIdentityWithoutStorageLocator() throws Exception {
        UnifiedFileDtos.ResourceIdentity identity = new UnifiedFileDtos.ResourceIdentity(
            "ldh_floor",
            "ldh_root",
            "lfh_6f0d5363-5487-4dd7-bf95-6d0700d78bc4",
            "lrh_revision",
            null,
            null,
            null,
            null
        );
        when(service.detail(
            503L,
            "workspace-token",
            "lfh_6f0d5363-5487-4dd7-bf95-6d0700d78bc4"
        )).thenReturn(new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "503",
                identity,
                "FILE",
                "ACTIVE",
                "OBJECT_STORED",
                Set.of()
            ),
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
            "启航华居项目 / 标准层",
            "AVAILABLE",
            "READY"
        ));

        mockMvc.perform(get(
                "/api/collaboration/projects/503/files-v2/files/"
                    + "lfh_6f0d5363-5487-4dd7-bf95-6d0700d78bc4"
            )
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.access.identity.fileId")
                .value("lfh_6f0d5363-5487-4dd7-bf95-6d0700d78bc4"))
            .andExpect(jsonPath("$.data.access.storageState").value("OBJECT_STORED"))
            .andExpect(jsonPath("$.data.name").value("结构模型.rvt"))
            .andExpect(jsonPath("$.data.storageUri").doesNotExist())
            .andExpect(jsonPath("$.data.bucket").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        verify(service).detail(
            503L,
            "workspace-token",
            "lfh_6f0d5363-5487-4dd7-bf95-6d0700d78bc4"
        );
    }

    private static UnifiedFileDtos.ResourceAccess directoryAccess(String directoryId) {
        return new UnifiedFileDtos.ResourceAccess(
            "503",
            new UnifiedFileDtos.ResourceIdentity(
                directoryId, null, null, null, null, null, null, null
            ),
            "DIRECTORY",
            "ACTIVE",
            "NOT_APPLICABLE",
            Set.of(),
            7L
        );
    }
}
