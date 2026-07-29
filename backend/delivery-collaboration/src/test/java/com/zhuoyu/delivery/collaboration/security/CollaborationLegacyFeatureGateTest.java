package com.zhuoyu.delivery.collaboration.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelController;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelService;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationLegacyFeatureGateTest {

    @Test
    void disabledRetryProcessingReturnsFeatureDisabledBeforeServiceInvocation() throws Exception {
        CollaborationModelService service = mock(CollaborationModelService.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new CollaborationModelController(
                    service,
                    new CollaborationProperties(),
                    false
                )
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(post(
                "/api/collaboration/projects/503/models/41/versions/77:retry-processing"
            ))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        verifyNoInteractions(service);
    }
}
