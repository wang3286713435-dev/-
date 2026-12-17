package com.zhuoyu.delivery.collaboration.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ProjectContextResponse;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class CollaborationControllerTest {

    @Test
    void projectContextCannotBeCachedAcrossMembersOfTheSameProject() {
        CollaborationApplicationService service = mock(CollaborationApplicationService.class);
        CollaborationController controller = new CollaborationController(service, new CollaborationProperties());
        when(service.requireContext(503L, "workspace")).thenReturn(new ProjectContextResponse(
            503L,
            "CTOWER",
            "C塔项目",
            "PROJECT_OWNER",
            "项目负责人",
            java.util.List.of("TEAM:VIEW:PROJECT"),
            null,
            java.util.List.of(),
            Instant.parse("2026-07-13T10:30:00Z"),
            false,
            false
        ));

        var response = controller.context(503L, "workspace");

        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data().roleCode()).isEqualTo("PROJECT_OWNER");
    }
}
