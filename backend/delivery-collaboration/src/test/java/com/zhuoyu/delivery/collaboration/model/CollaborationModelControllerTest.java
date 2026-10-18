package com.zhuoyu.delivery.collaboration.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationLegacyFeatureGate;
import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetAccessService;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectOwnerActionGuard;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.util.List;
import java.time.Instant;
import java.time.Duration;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.MediaType;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

class CollaborationModelControllerTest {

    private CollaborationModelService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(CollaborationModelService.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setModelMutationsEnabled(true);
        properties.setAssetShareEnabled(true);
        properties.setViewerEnabled(true);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new CollaborationModelController(service, properties)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void springRetryGateRequiresBothNewWorkerAndRetryActivation() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(
                CollaborationModelService.class,
                () -> mock(CollaborationModelService.class)
            )
            .withBean(
                CollaborationProperties.class,
                CollaborationProperties::new
            )
            .withUserConfiguration(CollaborationModelController.class);

        runner.withPropertyValues("bim-lw.retry.enabled=true")
            .run(context -> {
                CollaborationLegacyFeatureGate gate =
                    (CollaborationLegacyFeatureGate) ReflectionTestUtils.getField(
                        context.getBean(CollaborationModelController.class),
                        "legacyFeatureGate"
                    );
                assertThatThrownBy(gate::requireBimLwRetryEnabled)
                    .extracting("code")
                    .isEqualTo("FEATURE_DISABLED");
            });

        runner.withPropertyValues("delivery.bim-lw.activation.retry=true")
            .run(context -> {
                CollaborationLegacyFeatureGate gate =
                    (CollaborationLegacyFeatureGate) ReflectionTestUtils.getField(
                        context.getBean(CollaborationModelController.class),
                        "legacyFeatureGate"
                    );
                assertThatThrownBy(gate::requireBimLwRetryEnabled)
                    .extracting("code")
                    .isEqualTo("FEATURE_DISABLED");
            });

        runner.withPropertyValues(
                "delivery.bim-lw.activation.worker=true",
                "delivery.bim-lw.activation.retry=true"
            )
            .run(context -> {
                CollaborationLegacyFeatureGate gate =
                    (CollaborationLegacyFeatureGate) ReflectionTestUtils.getField(
                        context.getBean(CollaborationModelController.class),
                        "legacyFeatureGate"
                    );
                assertThatCode(gate::requireBimLwRetryEnabled)
                    .doesNotThrowAnyException();
            });
    }

    @Test
    void gateARejectsModelMutationsAndContentTicketsBeforeCallingTheService() throws Exception {
        MockMvc gated = MockMvcBuilders.standaloneSetup(
                new CollaborationModelController(
                    service,
                    new CollaborationProperties(),
                    false
                )
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        gated.perform(post("/api/collaboration/projects/503/models/41/versions/102/notes")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"test\"}"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/models/41/versions/102:retry-processing"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/models/41/versions/101/viewer-tickets"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/models/41/versions/101/download-tickets"))
            .andExpect(status().isForbidden());
        gated.perform(patch("/api/collaboration/projects/503/models/41/engineering-node")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"sectionNodeId\":62,\"reason\":\"test\"}"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/models/41:archive"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/models/41:restore"))
            .andExpect(status().isForbidden());

        verifyNoInteractions(service);
    }

    @Test
    void frozenListRouteUsesWorkspaceHeaderAndNeverCachesMemberData() throws Exception {
        when(service.listModels(503L, "workspace-token")).thenReturn(List.of(
            new CollaborationBimDtos.ModelSummary(41L, "B2 结构模型", 61L, 101L, 102L, false)
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/models")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].modelId").value(41))
            .andExpect(jsonPath("$.data[0].currentReadyRevisionId").value(101))
            .andExpect(jsonPath("$.data[0].latestUploadedRevisionId").value(102));

        verify(service).listModels(503L, "workspace-token");
    }

    @Test
    void frozenDetailAndVersionRoutesPreserveModelAndRevisionContext() throws Exception {
        when(service.getModel(503L, 41L, "workspace-token")).thenReturn(
            new CollaborationBimDtos.ModelSummary(41L, "B2 结构模型", 61L, 101L, 102L, false)
        );
        when(service.listVersions(503L, 41L, "workspace-token")).thenReturn(List.of(
            new CollaborationBimDtos.ModelRevision(
                101L, 1, "V1", "structure.rvt", 1024L, "初版", "READY",
                null, null, 7L, "张三", Instant.parse("2026-07-22T10:00:00Z"),
                Instant.parse("2026-07-22T10:05:00Z")
            )
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/models/41")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.modelId").value(41));

        mockMvc.perform(get("/api/collaboration/projects/503/models/41/versions")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].revisionId").value(101));

        verify(service).getModel(503L, 41L, "workspace-token");
        verify(service).listVersions(503L, 41L, "workspace-token");
    }

    @Test
    void frozenNoteAndRetryRoutesKeepRevisionUnderTheRequestedModel() throws Exception {
        var request = new CollaborationBimDtos.AddModelRevisionNoteRequest("复核结构节点");
        when(service.retryProcessing(503L, 41L, 102L, "workspace-token")).thenReturn(
            new CollaborationBimDtos.ModelRevision(
                102L, 2, "V2", "structure-v2.rvt", 2048L, "第二版", "PROCESSING",
                null, null, 7L, "张三", Instant.parse("2026-07-22T10:00:00Z"), null
            )
        );

        mockMvc.perform(post("/api/collaboration/projects/503/models/41/versions/102/notes")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"复核结构节点\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));

        mockMvc.perform(post("/api/collaboration/projects/503/models/41/versions/102:retry-processing")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.revisionId").value(102))
            .andExpect(jsonPath("$.data.status").value("PROCESSING"));

        verify(service).addRevisionNote(503L, 41L, 102L, "workspace-token", request);
        verify(service).retryProcessing(503L, 41L, 102L, "workspace-token");
    }

    @Test
    void frozenViewerAndDownloadTicketRoutesAreNoStoreAndViewerCookieIsSafelyScoped() throws Exception {
        Instant expiresAt = Instant.parse("2026-07-22T11:00:00Z");
        when(service.createViewerTicket(503L, 41L, 101L, "workspace-token")).thenReturn(
            new CollaborationModelService.IssuedViewerTicket(
                new CollaborationBimDtos.ViewerAccessTicket("opaque-viewer", 101L, 501L, expiresAt),
                "cookie-secret",
                "/api/collaboration/viewer-assets/opaque-viewer/",
                Duration.ofMinutes(5)
            )
        );
        when(service.createDownloadTicket(503L, 41L, 101L, "workspace-token")).thenReturn(
            new CollaborationBimDtos.AssetAccessTicket("opaque-download", expiresAt)
        );

        mockMvc.perform(post(
                "/api/collaboration/projects/503/models/41/versions/101/viewer-tickets"
            ).header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(header().string("Set-Cookie", Matchers.allOf(
                Matchers.containsString("ZHUOYU_COLLAB_VIEWER=cookie-secret"),
                Matchers.containsString("Path=/api/collaboration/viewer-assets/opaque-viewer/"),
                Matchers.containsString("Max-Age=300"),
                Matchers.containsString("Secure"),
                Matchers.containsString("HttpOnly"),
                Matchers.containsString("SameSite=Lax")
            )))
            .andExpect(jsonPath("$.data.handle").value("opaque-viewer"))
            .andExpect(jsonPath("$.data.revisionId").value(101))
            .andExpect(jsonPath("$.data.viewerTaskId").value(501));

        mockMvc.perform(post(
                "/api/collaboration/projects/503/models/41/versions/101/download-tickets"
            ).header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.handle").value("opaque-download"));
    }

    @Test
    void frozenOwnerRoutesKeepTheRequestedModelAndNeverCacheResults() throws Exception {
        var moved = new CollaborationBimDtos.ModelSummary(
            41L, "B2 结构模型", 62L, 101L, 102L, false
        );
        var archived = new CollaborationBimDtos.ModelSummary(
            41L, "B2 结构模型", 62L, 101L, 102L, true
        );
        var moveRequest = new CollaborationBimDtos.UpdateModelEngineeringNodeRequest(
            62L, "调整到地下室"
        );
        when(service.moveEngineeringNode(503L, 41L, "workspace-token", moveRequest)).thenReturn(moved);
        when(service.archive(503L, 41L, "workspace-token")).thenReturn(archived);
        when(service.restore(503L, 41L, "workspace-token")).thenReturn(moved);

        mockMvc.perform(patch("/api/collaboration/projects/503/models/41/engineering-node")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"sectionNodeId\":62,\"reason\":\"调整到地下室\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.sectionNodeId").value(62));

        mockMvc.perform(post("/api/collaboration/projects/503/models/41:archive")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.archived").value(true));

        mockMvc.perform(post("/api/collaboration/projects/503/models/41:restore")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.archived").value(false));
    }

    @Test
    void missingGatewayStillRegistersFacadeAndFailsExplicitlyAfterWorkspacePermission() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        var contextValue = new WorkspaceAccessContext(
            71L,
            7L,
            503L,
            91L,
            ProjectMembership.MemberType.INTERNAL,
            3L,
            Instant.parse("2026-07-22T12:00:00Z")
        );
        when(workspaceAccess.requireAccess(
            503L,
            "workspace-token",
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM",
                "VIEW",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        )).thenReturn(contextValue);

        contextRunner(workspaceAccess)
            .run(context -> {
                assertThat(context.getStartupFailure()).isNull();
                assertThat(context.getBeansOfType(CollaborationModelService.class)).hasSize(1);
                assertThat(context.getBeansOfType(CollaborationModelController.class)).hasSize(1);
                assertThatThrownBy(() -> context.getBean(CollaborationModelService.class)
                    .listModels(503L, "workspace-token"))
                    .isInstanceOfSatisfying(
                        com.zhuoyu.delivery.shared.exception.BusinessException.class,
                        exception -> {
                            assertThat(exception.getCode()).isEqualTo("COLLAB_MODEL_GATEWAY_UNAVAILABLE");
                            assertThat(exception.getStatus().value()).isEqualTo(503);
                        }
                    );
            });
    }

    @Test
    void providingGatewayKeepsExactlyOneServiceAndControllerBean() {
        WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
        contextRunner(workspaceAccess)
            .withBean(CollaborationModelGateway.class, () -> mock(CollaborationModelGateway.class))
            .run(context -> {
                assertThat(context.getStartupFailure()).isNull();
                assertThat(context.getBeansOfType(CollaborationModelService.class)).hasSize(1);
                assertThat(context.getBeansOfType(CollaborationModelController.class)).hasSize(1);
            });
    }

    private static ApplicationContextRunner contextRunner(WorkspaceAccessService workspaceAccess) {
        return new ApplicationContextRunner()
            .withBean(WorkspaceAccessService.class, () -> workspaceAccess)
            .withBean(ProjectOwnerActionGuard.class, () -> mock(ProjectOwnerActionGuard.class))
            .withBean(CollaborationApplicationService.class, () -> mock(CollaborationApplicationService.class))
            .withBean(AssetAccessService.class, () -> mock(AssetAccessService.class))
            .withBean(CollaborationProperties.class, CollaborationProperties::new)
            .withUserConfiguration(CollaborationModelService.class, CollaborationModelController.class);
    }
}
