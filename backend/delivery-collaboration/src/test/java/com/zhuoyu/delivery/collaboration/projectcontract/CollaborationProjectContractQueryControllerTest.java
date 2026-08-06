package com.zhuoyu.delivery.collaboration.projectcontract;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractAction;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.math.BigDecimal;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationProjectContractQueryControllerTest {

    @Test
    void returnsTheCanonicalProfileThroughTheWorkspaceSessionWithoutCaching() throws Exception {
        CollaborationProjectContractQueryService service = mock(
            CollaborationProjectContractQueryService.class
        );
        when(service.get(503L, "workspace-token")).thenReturn(profile());
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new CollaborationProjectContractQueryController(service)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get("/api/collaboration/projects/503/contract-profile")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("private")))
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.contractVersion")
                .value(ProjectContractQueryDtos.CONTRACT_VERSION))
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.editable").value(false))
            .andExpect(jsonPath("$.data.availableActions[0]").value("VIEW"))
            .andExpect(jsonPath("$.data.storageUri").doesNotExist())
            .andExpect(jsonPath("$.data.objectKey").doesNotExist());

        verify(service).get(503L, "workspace-token");
    }

    private static ProjectContractProfile profile() {
        return new ProjectContractProfile(
            ProjectContractQueryDtos.CONTRACT_VERSION,
            503L,
            "P-503",
            "启航华居项目",
            null,
            null,
            BigDecimal.ZERO,
            null,
            BigDecimal.ZERO,
            "UNSET",
            null,
            3,
            null,
            List.of(),
            null,
            null,
            null,
            false,
            List.of(ProjectContractAction.VIEW),
            0L
        );
    }
}
