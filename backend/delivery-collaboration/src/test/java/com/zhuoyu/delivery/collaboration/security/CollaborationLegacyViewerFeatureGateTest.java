package com.zhuoyu.delivery.collaboration.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationLegacyViewerFeatureGateTest {

    @Test
    void disabledViewerSessionReturnsFeatureDisabledBeforeIssuingAnyGrant() throws Exception {
        CollaborationApplicationService service = mock(CollaborationApplicationService.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new CollaborationController(service, new CollaborationProperties())
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(post("/api/collaboration/projects/503/viewer-sessions")
                .header(CollaborationController.SESSION_HEADER, "workspace")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jobId\":12}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"))
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

        verifyNoInteractions(service);
    }
}
