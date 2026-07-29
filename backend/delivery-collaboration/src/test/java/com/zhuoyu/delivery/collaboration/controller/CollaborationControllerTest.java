package com.zhuoyu.delivery.collaboration.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ProjectContextResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerBootstrapResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionGrant;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionRequest;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import java.time.Duration;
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

    @Test
    void viewerCookieIsHttpOnlySecureSameSiteAndScopedToOpaqueHandle() {
        CollaborationApplicationService service = mock(CollaborationApplicationService.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setViewerEnabled(true);
        CollaborationController controller = new CollaborationController(service, properties);
        String handle = "opaque-handle";
        ViewerBootstrapResponse bootstrap = new ViewerBootstrapResponse(
            handle, 12L, null,
            "/api/collaboration/viewer-assets/" + handle + "/model/root.glt",
            "/api/collaboration/viewer-assets/" + handle + "/static/ThreeJsEngine",
            "viewer-ticket", Instant.parse("2026-07-13T10:10:00Z")
        );
        when(service.createViewerSession(503L, "workspace", new ViewerSessionRequest(12L)))
            .thenReturn(new ViewerSessionGrant(
                bootstrap, "cookie-secret", "/api/collaboration/viewer-assets/" + handle + "/", Duration.ofMinutes(10)
            ));

        var response = controller.createViewerSession(503L, "workspace", new ViewerSessionRequest(12L));

        assertThat(response.getHeaders().getFirst("Set-Cookie"))
            .contains("ZHUOYU_COLLAB_VIEWER=cookie-secret")
            .contains("Path=/api/collaboration/viewer-assets/opaque-handle/")
            .contains("Max-Age=600")
            .contains("Secure")
            .contains("HttpOnly")
            .contains("SameSite=Lax");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data()).isEqualTo(bootstrap);
    }
}
