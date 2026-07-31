package com.zhuoyu.delivery.collaboration.portal;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthController;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.time.Instant;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationPortalControllerTest {

    private static final String COLLAB_ORIGIN = "https://collab.zhuoyusmart.top";

    private CollaborationPortalService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(CollaborationPortalService.class);
        CollaborationProperties properties = new CollaborationProperties();
        mockMvc = MockMvcBuilders.standaloneSetup(new CollaborationPortalController(
                service,
                new CollaborationOriginGuard(properties)
            ))
            .setMessageConverters(new MappingJackson2HttpMessageConverter(
                Jackson2ObjectMapperBuilder.json()
                    .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                    .build()
            ))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void getLobbyProjectsUsesTheHttpOnlyLobbyCookieAndReturnsNoStore() throws Exception {
        when(service.listProjects("lobby-cookie")).thenReturn(List.of(
            new PortalDtos.ProjectSummary(503L, "P-A", "甲项目", List.of("项目负责人"))
        ));

        mockMvc.perform(get("/api/collaboration/me/projects")
                .cookie(new Cookie("ZHUOYU_COLLAB_LOBBY", "lobby-cookie")))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].projectId").value(503))
            .andExpect(jsonPath("$.data[0].projectCode").value("P-A"))
            .andExpect(jsonPath("$.data[0].projectName").value("甲项目"))
            .andExpect(jsonPath("$.data[0].roleNames[0]").value("项目负责人"));

        verify(service).listProjects("lobby-cookie");
    }

    @Test
    void enterProjectUsesTheBoundCookieAndCsrfWithoutReturningAWorkspaceSecret() throws Exception {
        when(service.enterProject("lobby-cookie", "csrf-project-a", 503L)).thenReturn(
            new CollaborationDtos.BoundWorkspaceResponse(
                503L, "甲项目", "PARTICIPANT", "参与人",
                "/p/503/overview", Instant.parse("2026-07-13T13:00:00Z")
            )
        );

        mockMvc.perform(post("/api/collaboration/projects/503:enter")
                .header("Origin", COLLAB_ORIGIN)
                .header(CollaborationWebAuthController.CSRF_HEADER, "csrf-project-a")
                .cookie(new Cookie("ZHUOYU_COLLAB_LOBBY", "lobby-cookie")))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.sessionToken").doesNotExist())
            .andExpect(jsonPath("$.data.webSessionId").doesNotExist())
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.targetPath").value("/p/503/overview"));

        verify(service).enterProject("lobby-cookie", "csrf-project-a", 503L);
    }

    @Test
    void archivedEntryReturnsOnlyTheHistoricalMessagesTarget() throws Exception {
        when(service.enterProject("lobby-cookie", "csrf-project-a", 503L)).thenReturn(
            new CollaborationDtos.BoundWorkspaceResponse(
                503L, "甲项目", "PARTICIPANT", "参与人",
                "/p/503/messages", Instant.parse("2026-07-13T13:00:00Z")
            )
        );

        mockMvc.perform(post("/api/collaboration/projects/503:enter")
                .header("Origin", COLLAB_ORIGIN)
                .header(CollaborationWebAuthController.CSRF_HEADER, "csrf-project-a")
                .cookie(new Cookie("ZHUOYU_COLLAB_LOBBY", "lobby-cookie")))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.targetPath").value("/p/503/messages"))
            .andExpect(jsonPath("$.data.sessionToken").doesNotExist());

        verify(service).enterProject("lobby-cookie", "csrf-project-a", 503L);
    }

    @Test
    void enterProjectRejectsMissingOrWrongOriginBeforeCallingTheService() throws Exception {
        mockMvc.perform(post("/api/collaboration/projects/503:enter")
                .header(CollaborationWebAuthController.CSRF_HEADER, "csrf-project-a")
                .cookie(new Cookie("ZHUOYU_COLLAB_LOBBY", "lobby-cookie")))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("COLLABORATION_ORIGIN_INVALID"));
        mockMvc.perform(post("/api/collaboration/projects/503:enter")
                .header("Origin", "https://collab.zhuoyusmart.top.evil.example")
                .header(CollaborationWebAuthController.CSRF_HEADER, "csrf-project-a")
                .cookie(new Cookie("ZHUOYU_COLLAB_LOBBY", "lobby-cookie")))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("COLLABORATION_ORIGIN_INVALID"));

        verify(service, org.mockito.Mockito.never()).enterProject(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void membersUseTheWorkspaceHeaderAndNeverExposeTheRawPhone() throws Exception {
        when(service.listMembers(503L, "workspace-token")).thenReturn(List.of(
            new PortalDtos.CollaborationProjectMemberDirectoryEntry(
                81L, 7L, "参与人", "138****8000", "INTERNAL", 301L, "建设单位",
                List.of(901L), List.of("参与人"), "ACTIVE", 4L,
                PortalDtos.DirectConversationState.AVAILABLE,
                "mbr_opaque_target",
                false
            )
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/members")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].memberId").value(81))
            .andExpect(jsonPath("$.data[0].phoneMasked").value("138****8000"))
            .andExpect(jsonPath("$.data[0].phoneNumber").doesNotExist())
            .andExpect(jsonPath("$.data[0].roleIds[0]").value(901))
            .andExpect(jsonPath("$.data[0].authVersion").value(4))
            .andExpect(jsonPath("$.data[0].directConversationState").value("AVAILABLE"))
            .andExpect(jsonPath("$.data[0].directConversationTargetId").value("mbr_opaque_target"))
            .andExpect(jsonPath("$.data[0].isCurrentUser").value(false));

        verify(service).listMembers(503L, "workspace-token");
    }

    @Test
    void rolesExposePermissionsIncludingDisciplineAndSharedScopes() throws Exception {
        when(service.listRoles(503L, "workspace-token")).thenReturn(List.of(
            new PortalDtos.ProjectRole(
                901L, "DESIGN_LEAD", "专业负责人", "负责设计文件复核", "CUSTOM", "ACTIVE", false,
                List.of(
                    new PortalDtos.RolePermission("DESIGN", "READ", "DISCIPLINE"),
                    new PortalDtos.RolePermission("FILE", "READ", "SHARED")
                )
            )
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/roles")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].roleId").value(901))
            .andExpect(jsonPath("$.data[0].description").value("负责设计文件复核"))
            .andExpect(jsonPath("$.data[0].roleType").value("CUSTOM"))
            .andExpect(jsonPath("$.data[0].status").value("ACTIVE"))
            .andExpect(jsonPath("$.data[0].builtIn").value(false))
            .andExpect(jsonPath("$.data[0].permissions[0].module").value("DESIGN"))
            .andExpect(jsonPath("$.data[0].permissions[0].dataScope").value("DISCIPLINE"))
            .andExpect(jsonPath("$.data[0].permissions[1].dataScope").value("SHARED"));

        verify(service).listRoles(503L, "workspace-token");
    }

    @Test
    void unitsFollowTheFlatV48ContractWithoutAnInventedParentUnit() throws Exception {
        when(service.listUnits(503L, "workspace-token")).thenReturn(List.of(
            new PortalDtos.ProjectUnit(301L, "建设单位", "OWNER", "ACTIVE")
        ));

        mockMvc.perform(get("/api/collaboration/projects/503/units")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data[0].unitId").value(301))
            .andExpect(jsonPath("$.data[0].unitName").value("建设单位"))
            .andExpect(jsonPath("$.data[0].unitType").value("OWNER"))
            .andExpect(jsonPath("$.data[0].status").value("ACTIVE"))
            .andExpect(jsonPath("$.data[0].parentUnitId").doesNotExist());

        verify(service).listUnits(503L, "workspace-token");
    }
}
