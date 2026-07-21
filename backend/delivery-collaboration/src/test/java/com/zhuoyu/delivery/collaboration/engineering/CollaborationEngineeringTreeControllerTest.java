package com.zhuoyu.delivery.collaboration.engineering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationEngineeringTreeControllerTest {

    private CollaborationEngineeringTreeService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(CollaborationEngineeringTreeService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new CollaborationEngineeringTreeController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void frozenRouteUsesWorkspaceHeaderAndReturnsNoStoreNestedTree() throws Exception {
        when(service.getTree(503L, "workspace-token")).thenReturn(List.of(
            new EngineeringTreeDtos.Node(
                10L,
                null,
                "B2",
                "B2",
                "B2",
                List.of(new EngineeringTreeDtos.Node(
                    11L,
                    10L,
                    "STRUCTURE",
                    "结构",
                    "B2 / 结构",
                    List.of()
                ))
            )
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/engineering-tree")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].id").value(10))
            .andExpect(jsonPath("$.data[0].parentId").doesNotExist())
            .andExpect(jsonPath("$.data[0].code").value("B2"))
            .andExpect(jsonPath("$.data[0].name").value("B2"))
            .andExpect(jsonPath("$.data[0].pathLabel").value("B2"))
            .andExpect(jsonPath("$.data[0].children[0].id").value(11))
            .andExpect(jsonPath("$.data[0].children[0].children").isEmpty());

        verify(service).getTree(503L, "workspace-token");
    }

    @Test
    void missingGatewayLeavesCandidateUnregisteredWithoutBreakingApplicationStartup() {
        new ApplicationContextRunner()
            .withUserConfiguration(
                CollaborationEngineeringTreeService.class,
                CollaborationEngineeringTreeController.class
            )
            .run(context -> {
                assertThat(context.getStartupFailure()).isNull();
                assertThat(context.getBeansOfType(CollaborationEngineeringTreeService.class)).isEmpty();
                assertThat(context.getBeansOfType(CollaborationEngineeringTreeController.class)).isEmpty();
            });
    }

    @Test
    void providingTheSharedGatewayActivatesTheCandidateFacade() {
        new ApplicationContextRunner()
            .withBean(WorkspaceAccessService.class, () -> mock(WorkspaceAccessService.class))
            .withBean(EngineeringTreeGateway.class, () -> mock(EngineeringTreeGateway.class))
            .withUserConfiguration(
                CollaborationEngineeringTreeService.class,
                CollaborationEngineeringTreeController.class
            )
            .run(context -> {
                assertThat(context.getStartupFailure()).isNull();
                assertThat(context.getBeansOfType(CollaborationEngineeringTreeService.class)).hasSize(1);
                assertThat(context.getBeansOfType(CollaborationEngineeringTreeController.class)).hasSize(1);
            });
    }
}
