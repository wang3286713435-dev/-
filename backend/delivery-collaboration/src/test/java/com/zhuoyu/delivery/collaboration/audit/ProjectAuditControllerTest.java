package com.zhuoyu.delivery.collaboration.audit;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditDtos.AuditEvent;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditDtos.AuditEventPage;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditDtos.AuditTarget;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ProjectAuditControllerTest {

    @Test
    void exposesTheFrozenAuditRouteWithCursorLimitAndNoStoreResponse() throws Exception {
        ProjectAuditQueryService service = mock(ProjectAuditQueryService.class);
        when(service.list(503L, "workspace-token", "aud_cursor", 25)).thenReturn(
            new AuditEventPage(
                503L,
                List.of(new AuditEvent(
                    "0123456789abcdef0123456789abcdef",
                    "act_safe",
                    "collaboration.message.send",
                    "SENT",
                    new AuditTarget("COLLABORATION_MESSAGE", "tgt_safe"),
                    Instant.parse("2026-07-28T10:03:00Z")
                )),
                "aud_next",
                true
            )
        );
        var mockMvc = MockMvcBuilders.standaloneSetup(
            new ProjectAuditController(service)
        ).build();

        mockMvc.perform(get("/api/collaboration/projects/503/audit-events")
                .header("X-Collaboration-Session", "workspace-token")
                .queryParam("cursor", "aud_cursor")
                .queryParam("limit", "25"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.items[0].actor").value("act_safe"))
            .andExpect(jsonPath("$.data.items[0].target.id").value("tgt_safe"))
            .andExpect(jsonPath("$.data.items[0].detailsJson").doesNotExist())
            .andExpect(jsonPath("$.data.items[0].body").doesNotExist());

        verify(service).list(503L, "workspace-token", "aud_cursor", 25);
    }
}
