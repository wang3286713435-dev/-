package com.zhuoyu.delivery.collaboration.webinvitation;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.time.Instant;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WebInvitationControllerTest {

    private CollaborationApplicationService collaborationService;
    private WebInvitationApplicationService invitationService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        collaborationService = mock(CollaborationApplicationService.class);
        invitationService = mock(WebInvitationApplicationService.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setExternalMembersEnabled(true);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new WebInvitationController(collaborationService, invitationService, properties)
            )
            .setMessageConverters(new MappingJackson2HttpMessageConverter(
                Jackson2ObjectMapperBuilder.json()
                    .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                    .build()
            ))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void gateARejectsExternalInvitationEndpointsBeforeCallingTheService() throws Exception {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setExternalMembersEnabled(false);
        MockMvc gateAMockMvc = MockMvcBuilders.standaloneSetup(
                new WebInvitationController(collaborationService, invitationService, properties)
            )
            .setMessageConverters(new MappingJackson2HttpMessageConverter(
                Jackson2ObjectMapperBuilder.json().build()
            ))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        gateAMockMvc.perform(post("/api/collaboration/auth/web-invitations/preview")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"activationId\":\"" + "a".repeat(43) + "\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        gateAMockMvc.perform(post("/api/collaboration/auth/web-invitations/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "activationId":"%s",
                      "phoneNumber":"13800138000",
                      "displayName":"外部顾问",
                      "password":"strong-password"
                    }
                    """.formatted("b".repeat(43))))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        gateAMockMvc.perform(post("/api/collaboration/projects/503/web-invitations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "inviteeName":"外部顾问",
                      "phoneNumber":"13800138000",
                      "roleId":901
                    }
                    """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        gateAMockMvc.perform(get("/api/collaboration/projects/503/web-invitations"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        gateAMockMvc.perform(post(
                "/api/collaboration/projects/503/web-invitations/701:revoke"
            ))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        verifyNoInteractions(collaborationService, invitationService);
    }

    @Test
    void previewIsPublicNoStoreAndUsesOnlyTheOpaqueActivationId() throws Exception {
        String activationId = "a".repeat(43);
        when(invitationService.preview(activationId)).thenReturn(new WebInvitationDtos.PreviewResponse(
            503L,
            "甲项目",
            "外部顾问",
            "138****8000",
            "设计单位",
            "外部参与方",
            Instant.parse("2026-07-14T13:00:00Z")
        ));

        mockMvc.perform(post("/api/collaboration/auth/web-invitations/preview")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"activationId\":\"" + activationId + "\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.phoneMasked").value("138****8000"))
            .andExpect(jsonPath("$.data.phoneNumber").doesNotExist());

        verify(invitationService).preview(activationId);
    }

    @Test
    void activateMapsThePublicWebFormWithoutAcceptingAProjectIdFromTheBrowser() throws Exception {
        String activationId = "b".repeat(43);
        var activation = new WebInvitationDtos.ActivationRequest(
            "13800138000", "外部顾问", "strong-password"
        );
        when(invitationService.activate(activationId, activation)).thenReturn(
            new WebInvitationDtos.ActivationResponse(17L, 503L, "甲项目", "COLLAB_EXTERNAL")
        );

        mockMvc.perform(post("/api/collaboration/auth/web-invitations/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "activationId":"%s",
                      "phoneNumber":"13800138000",
                      "displayName":"外部顾问",
                      "password":"strong-password"
                    }
                    """.formatted(activationId)))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.userId").value(17))
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.accountType").value("COLLAB_EXTERNAL"));

        verify(invitationService).activate(activationId, activation);
    }

    @Test
    void createAuthorizesTheProjectOwnerFirstAndUsesOneRoleWithTheFixedTwentyFourHourService() throws Exception {
        var project = new AccessibleProject(503L, "P-A", "甲项目", "BUILDING", "ACTIVE", null, null, null);
        when(collaborationService.requireProjectAdminWorkspace(503L, "workspace-token"))
            .thenReturn(new CollaborationApplicationService.WorkspaceAuthorization(
                7L, project, Instant.parse("2026-07-13T14:00:00Z")
            ));
        var createRequest = new WebInvitationDtos.CreateRequest(
            "外部顾问", "13800138000", 301L, 901L
        );
        when(invitationService.create(503L, 7L, createRequest)).thenReturn(
            new WebInvitationDtos.CreatedResponse(
                701L, "c".repeat(43), Instant.parse("2026-07-14T13:00:00Z")
            )
        );

        mockMvc.perform(post("/api/collaboration/projects/503/web-invitations")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "inviteeName":"外部顾问",
                      "phoneNumber":"13800138000",
                      "unitId":301,
                      "roleId":901
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.invitationId").value(701))
            .andExpect(jsonPath("$.data.activationId").value("c".repeat(43)))
            .andExpect(jsonPath("$.data.expiresAt").value("2026-07-14T13:00:00Z"));

        var order = inOrder(collaborationService, invitationService);
        order.verify(collaborationService).requireProjectAdminWorkspace(503L, "workspace-token");
        order.verify(invitationService).create(503L, 7L, createRequest);
    }

    @Test
    void listAuthorizesTheCurrentProjectOwnerBeforeReadingOnlyThatProjectsInvitations() throws Exception {
        var project = new AccessibleProject(503L, "P-A", "甲项目", "BUILDING", "ACTIVE", null, null, null);
        when(collaborationService.requireProjectAdminWorkspace(503L, "workspace-token"))
            .thenReturn(new CollaborationApplicationService.WorkspaceAuthorization(
                7L, project, Instant.parse("2026-07-13T14:00:00Z")
            ));
        when(invitationService.list(503L, 7L)).thenReturn(java.util.List.of(
            new WebInvitationDtos.ManagementResponse(
                701L, "外部顾问", "138****8000", "设计单位", "外部参与方", "ISSUED",
                Instant.parse("2026-07-14T13:00:00Z"), null, null, Instant.parse("2026-07-13T13:00:00Z")
            )
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/web-invitations")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].invitationId").value(701))
            .andExpect(jsonPath("$.data[0].phoneMasked").value("138****8000"))
            .andExpect(jsonPath("$.data[0].phoneNumber").doesNotExist());

        var order = inOrder(collaborationService, invitationService);
        order.verify(collaborationService).requireProjectAdminWorkspace(503L, "workspace-token");
        order.verify(invitationService).list(503L, 7L);
    }

    @Test
    void revokeAuthorizesTheCurrentProjectOwnerBeforeMutatingTheScopedInvitation() throws Exception {
        var project = new AccessibleProject(503L, "P-A", "甲项目", "BUILDING", "ACTIVE", null, null, null);
        when(collaborationService.requireProjectAdminWorkspace(503L, "workspace-token"))
            .thenReturn(new CollaborationApplicationService.WorkspaceAuthorization(
                7L, project, Instant.parse("2026-07-13T14:00:00Z")
            ));

        mockMvc.perform(post("/api/collaboration/projects/503/web-invitations/701:revoke")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.code").value("OK"));

        var order = inOrder(collaborationService, invitationService);
        order.verify(collaborationService).requireProjectAdminWorkspace(503L, "workspace-token");
        order.verify(invitationService).revoke(503L, 7L, 701L);
    }

    @Test
    void createRejectsTheRemovedClientControlledExpiryField() throws Exception {
        mockMvc.perform(post("/api/collaboration/projects/503/web-invitations")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "inviteeName":"外部顾问",
                      "phoneNumber":"13800138000",
                      "roleId":901,
                      "expiresInHours":720
                    }
                    """))
            .andExpect(status().isBadRequest());

        verify(collaborationService, never()).requireProjectAdminWorkspace(any(), any());
        verify(invitationService, never()).create(any(), any(), any());
    }
}
