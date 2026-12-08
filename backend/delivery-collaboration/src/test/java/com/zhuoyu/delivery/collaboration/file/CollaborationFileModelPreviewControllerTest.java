package com.zhuoyu.delivery.collaboration.file;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationFileModelPreviewControllerTest {

    private static final String FILE_ID =
        "cfh_123e4567-e89b-12d3-a456-426614174000";
    private CollaborationFileModelPreviewService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(CollaborationFileModelPreviewService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
            new CollaborationFileModelPreviewController(service)
        ).build();
    }

    @Test
    void allThreeIntentRoutesAreNoStoreAndKeepOpaqueIds() throws Exception {
        when(service.open(505L, FILE_ID, "workspace", null)).thenReturn(result());
        when(service.status(505L, FILE_ID, "workspace", null)).thenReturn(result());
        when(service.retry(505L, FILE_ID, "workspace", null)).thenReturn(result());

        mockMvc.perform(post(path(":open-model-preview"))
                .header(CollaborationController.SESSION_HEADER, "workspace"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", containsString("no-store")))
            .andExpect(jsonPath("$.data.fileId").value(FILE_ID));
        mockMvc.perform(get(path("/model-preview-status"))
                .header(CollaborationController.SESSION_HEADER, "workspace"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", containsString("no-store")));
        mockMvc.perform(post(path(":retry-model-preview"))
                .header(CollaborationController.SESSION_HEADER, "workspace"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", containsString("no-store")));

        verify(service).open(505L, FILE_ID, "workspace", null);
        verify(service).status(505L, FILE_ID, "workspace", null);
        verify(service).retry(505L, FILE_ID, "workspace", null);
    }

    @Test
    void dashboardRouteIsPagedAndNoStore() throws Exception {
        when(service.dashboard(505L, null, 25, "workspace"))
            .thenReturn(dashboard());

        mockMvc.perform(get("/api/collaboration/projects/505/bim-lw/dashboard")
                .param("pageSize", "25")
                .header(CollaborationController.SESSION_HEADER, "workspace"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", containsString("no-store")))
            .andExpect(jsonPath("$.data.projectId").value("505"))
            .andExpect(jsonPath("$.data.summary.ifcTotal").value(0));

        verify(service).dashboard(505L, null, 25, "workspace");
    }

    private static String path(String suffix) {
        return "/api/collaboration/projects/505/files-v2/files/" + FILE_ID + suffix;
    }

    private static BimLwDtos.FileModelPreviewResult result() {
        return new BimLwDtos.FileModelPreviewResult(
            "505",
            FILE_ID,
            null,
            BimLwDtos.ModelPreviewState.SOURCE_NOT_READY,
            Set.of(BimLwDtos.ModelPreviewAction.VIEW_MODEL),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
    }

    private static BimLwDtos.ProjectBimLwDashboard dashboard() {
        return new BimLwDtos.ProjectBimLwDashboard(
            "505",
            new BimLwDtos.ProjectBimLwSummary(0, 0, 0, 0, 0, 0, 0, 0),
            java.util.List.of(),
            null,
            false
        );
    }
}
