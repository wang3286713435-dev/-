package com.zhuoyu.delivery.collaboration.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingController;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationMessagingFeatureFilterTest {

    private static final String SEND_ROUTE =
        "/api/collaboration/projects/503/conversations/"
            + "cnv_0123456789abcdef0123456789abcdef/messages";

    @Test
    void disabledRouteReturnsStable404BeforeMissingOrMalformedJsonIsParsed() throws Exception {
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
        CollaborationMessagingService service = mock(CollaborationMessagingService.class);
        MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new CollaborationMessagingController(service))
            .addFilters(new CollaborationMessagingFeatureFilter(
                properties,
                new ObjectMapper().findAndRegisterModules()
            ))
            .build();

        mvc.perform(post(SEND_ROUTE).contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isNotFound())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
        mvc.perform(post(SEND_ROUTE)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{not-json"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
        mvc.perform(post("/api/collaboration/projects/503/direct-conversations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{not-json"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
        mvc.perform(get("/api/collaboration/projects/503/unread-summary"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        verifyNoInteractions(service);
    }
}
