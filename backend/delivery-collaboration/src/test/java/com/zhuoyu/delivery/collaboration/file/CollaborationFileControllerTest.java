package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.util.Arrays;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationFileControllerTest {

    private CollaborationFileService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(CollaborationFileService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new CollaborationFileController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void frozenRouteUsesWorkspaceHeaderAndReturnsNoStoreMinimalSummary() throws Exception {
        when(service.listFiles(503L, "workspace-token")).thenReturn(List.of(
            new FileDtos.CollaborationFileSummary(
                71L,
                "结构模型.rvt",
                "MODEL",
                "application/octet-stream",
                4096L,
                701L
            )
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/files")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].fileId").value(71))
            .andExpect(jsonPath("$.data[0].originalName").value("结构模型.rvt"))
            .andExpect(jsonPath("$.data[0].fileKind").value("MODEL"))
            .andExpect(jsonPath("$.data[0].mimeType").value("application/octet-stream"))
            .andExpect(jsonPath("$.data[0].sizeBytes").value(4096))
            .andExpect(jsonPath("$.data[0].currentRevisionId").value(701))
            .andExpect(jsonPath("$.data[0].storageUri").doesNotExist())
            .andExpect(jsonPath("$.data[0].checksum").doesNotExist());

        verify(service).listFiles(503L, "workspace-token");
    }

    @Test
    void responseRecordExposesExactlyTheSixFrozenProperties() {
        assertThat(Arrays.stream(FileDtos.CollaborationFileSummary.class.getRecordComponents())
            .map(component -> component.getName()))
            .containsExactly(
                "fileId",
                "originalName",
                "fileKind",
                "mimeType",
                "sizeBytes",
                "currentRevisionId"
            );
    }

    @Test
    void facadeIsNotConditionallyHiddenByComponentScanOrder() {
        assertThat(CollaborationFileService.class.getAnnotation(ConditionalOnBean.class)).isNull();
        assertThat(CollaborationFileController.class.getAnnotation(ConditionalOnBean.class)).isNull();
    }

    @Test
    void providingGatewayActivatesTheFacade() {
        new ApplicationContextRunner()
            .withBean(WorkspaceAccessService.class, () -> mock(WorkspaceAccessService.class))
            .withBean(SharedFileGateway.class, () -> mock(SharedFileGateway.class))
            .withUserConfiguration(CollaborationFileService.class, CollaborationFileController.class)
            .run(context -> {
                assertThat(context.getStartupFailure()).isNull();
                assertThat(context.getBeansOfType(CollaborationFileService.class)).hasSize(1);
                assertThat(context.getBeansOfType(CollaborationFileController.class)).hasSize(1);
            });
    }
}
