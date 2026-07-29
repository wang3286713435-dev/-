package com.zhuoyu.delivery.collaboration.membership.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamManagementService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectUnit;
import com.zhuoyu.delivery.collaboration.portal.JdbcCollaborationPortalRepository;
import com.zhuoyu.delivery.collaboration.portal.PortalDtos;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ProjectTeamControllerTest {

    private CollaborationApplicationService collaborationService;
    private ProjectTeamManagementService managementService;
    private JdbcCollaborationPortalRepository portalRepository;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        collaborationService = mock(CollaborationApplicationService.class);
        managementService = mock(ProjectTeamManagementService.class);
        portalRepository = mock(JdbcCollaborationPortalRepository.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setTeamManagementEnabled(true);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new ProjectTeamController(
                    collaborationService,
                    managementService,
                    portalRepository,
                    properties
                )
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
    void gateARejectsEveryTeamWriteBeforeAuthorizationOrMutation() throws Exception {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setTeamManagementEnabled(false);
        MockMvc gated = MockMvcBuilders.standaloneSetup(
                new ProjectTeamController(
                    collaborationService,
                    managementService,
                    portalRepository,
                    properties
                )
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        gated.perform(patch("/api/collaboration/projects/503/members/81")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"unitId\":301}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
        gated.perform(put("/api/collaboration/projects/503/members/81/roles")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleIds\":[901],\"changeReason\":\"test\"}"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/members/81:disable")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"changeReason\":\"test\"}"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/roles")
                .contentType(MediaType.APPLICATION_JSON)
                .content(roleJson("BIM查看人", "只读", null)))
            .andExpect(status().isForbidden());
        gated.perform(patch("/api/collaboration/projects/503/roles/901")
                .contentType(MediaType.APPLICATION_JSON)
                .content(roleJson("BIM复核人", "只读", "test")))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/roles/901:disable")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"changeReason\":\"test\"}"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/units")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"unitName\":\"项目顾问\"}"))
            .andExpect(status().isForbidden());
        gated.perform(patch("/api/collaboration/projects/503/units/301")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"unitName\":\"设计顾问\",\"unitType\":\"DESIGN\"}"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/projects/503/units/301:disable"))
            .andExpect(status().isForbidden());

        verifyNoInteractions(collaborationService, managementService, portalRepository);
    }

    @Test
    void updatesMemberUnitUsingOnlyTheWorkspaceActorAndReturnsTheFrozenMemberShape() throws Exception {
        authorize(503L, 7L);
        ProjectMembership updated = member(81L, 503L, 17L, 301L, 5L);
        when(managementService.updateMemberUnit(7L, 503L, 81L, 301L)).thenReturn(updated);
        when(portalRepository.findProjectMembers(503L)).thenReturn(List.of(memberResponse()));

        mockMvc.perform(patch("/api/collaboration/projects/503/members/81")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"unitId\":301}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.memberId").value(81))
            .andExpect(jsonPath("$.data.userId").value(17))
            .andExpect(jsonPath("$.data.phoneMasked").value("138****8000"))
            .andExpect(jsonPath("$.data.phoneNumber").doesNotExist())
            .andExpect(jsonPath("$.data.roleIds[0]").value(901))
            .andExpect(jsonPath("$.data.authVersion").value(5));

        var order = inOrder(collaborationService, managementService, portalRepository);
        order.verify(collaborationService).requireProjectAdminWorkspace(503L, "workspace-token");
        order.verify(managementService).updateMemberUnit(7L, 503L, 81L, 301L);
        order.verify(portalRepository).findProjectMembers(503L);
    }

    @Test
    void replacesMemberRolesAndRequiresAChangeReason() throws Exception {
        authorize(503L, 7L);
        when(managementService.replaceMemberRoles(7L, 503L, 81L, List.of(901L), "岗位调整"))
            .thenReturn(new ProjectTeamManagementService.MemberRolesUpdate(
                member(81L, 503L, 17L, 301L, 5L),
                List.of(role(901L, 503L, "PARTICIPANT", "参与人"))
            ));
        when(portalRepository.findProjectMembers(503L)).thenReturn(List.of(memberResponse()));

        mockMvc.perform(put("/api/collaboration/projects/503/members/81/roles")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleIds\":[901],\"changeReason\":\"岗位调整\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.roleNames[0]").value("参与人"));

        verify(managementService).replaceMemberRoles(7L, 503L, 81L, List.of(901L), "岗位调整");

        mockMvc.perform(put("/api/collaboration/projects/503/members/81/roles")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleIds\":[901],\"changeReason\":\"\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void disablesOnlyTheScopedMemberWithTheServerResolvedActor() throws Exception {
        authorize(503L, 7L);

        mockMvc.perform(post("/api/collaboration/projects/503/members/81:disable")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"changeReason\":\"外部服务已结束\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("OK"));

        verify(managementService).disableMember(7L, 503L, 81L, "外部服务已结束");
    }

    @Test
    void createsAndUpdatesCustomRoleWithTheFrozenPermissionShape() throws Exception {
        authorize(503L, 7L);
        List<ProjectPermission> permissions = List.of(new ProjectPermission("BIM", "VIEW", DataScope.SHARED));
        ProjectRole created = role(901L, 503L, "CUSTOM_X", "BIM查看人");
        when(managementService.createCustomRole(7L, 503L, "BIM查看人", "外部协同查看", permissions))
            .thenReturn(created);
        when(managementService.updateCustomRole(
            7L, 503L, 901L, "BIM复核人", "只读复核", permissions, "职责调整"
        )).thenReturn(new ProjectRole(
            901L, 503L, "CUSTOM_X", "BIM复核人", "只读复核",
            ProjectRole.Type.CUSTOM, ProjectRole.Status.ACTIVE
        ));

        mockMvc.perform(post("/api/collaboration/projects/503/roles")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(roleJson("BIM查看人", "外部协同查看", null)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.roleId").value(901))
            .andExpect(jsonPath("$.data.roleType").value("CUSTOM"))
            .andExpect(jsonPath("$.data.builtIn").value(false))
            .andExpect(jsonPath("$.data.permissions[0].module").value("BIM"))
            .andExpect(jsonPath("$.data.permissions[0].action").value("VIEW"))
            .andExpect(jsonPath("$.data.permissions[0].dataScope").value("SHARED"));

        mockMvc.perform(patch("/api/collaboration/projects/503/roles/901")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(roleJson("BIM复核人", "只读复核", "职责调整")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.roleName").value("BIM复核人"));

        verify(managementService).createCustomRole(7L, 503L, "BIM查看人", "外部协同查看", permissions);
        verify(managementService).updateCustomRole(
            7L, 503L, 901L, "BIM复核人", "只读复核", permissions, "职责调整"
        );
    }

    @Test
    void disablesOnlyTheScopedCustomRole() throws Exception {
        authorize(503L, 7L);

        mockMvc.perform(post("/api/collaboration/projects/503/roles/901:disable")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"changeReason\":\"角色不再使用\"}"))
            .andExpect(status().isOk());

        verify(managementService).disableCustomRole(7L, 503L, 901L, "角色不再使用");
    }

    @Test
    void createsUpdatesAndDisablesUnitsWithOtherAsTheCreateDefault() throws Exception {
        authorize(503L, 7L);
        when(managementService.createUnit(7L, 503L, "项目顾问", "OTHER"))
            .thenReturn(unit(301L, 503L, "项目顾问", ProjectUnit.Type.OTHER));
        when(managementService.updateUnit(7L, 503L, 301L, "设计顾问", "DESIGN"))
            .thenReturn(unit(301L, 503L, "设计顾问", ProjectUnit.Type.DESIGN));

        mockMvc.perform(post("/api/collaboration/projects/503/units")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"unitName\":\"项目顾问\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.unitName").value("项目顾问"))
            .andExpect(jsonPath("$.data.unitType").value("OTHER"));

        mockMvc.perform(patch("/api/collaboration/projects/503/units/301")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"unitName\":\"设计顾问\",\"unitType\":\"DESIGN\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.unitType").value("DESIGN"));

        mockMvc.perform(post("/api/collaboration/projects/503/units/301:disable")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk());

        verify(managementService).createUnit(7L, 503L, "项目顾问", "OTHER");
        verify(managementService).updateUnit(7L, 503L, 301L, "设计顾问", "DESIGN");
        verify(managementService).disableUnit(7L, 503L, 301L);
    }

    @Test
    void validationRunsBeforeWorkspaceAuthorization() throws Exception {
        mockMvc.perform(post("/api/collaboration/projects/503/roles")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleName\":\"\",\"permissions\":[]}"))
            .andExpect(status().isBadRequest());

        verify(collaborationService, never()).requireProjectAdminWorkspace(any(), any());
        verify(managementService, never()).createCustomRole(any(), any(), any(), any(), any());
    }

    private void authorize(Long projectId, Long userId) {
        var project = new AccessibleProject(projectId, "P-A", "甲项目", "BUILDING", "ACTIVE", null, null, null);
        when(collaborationService.requireProjectAdminWorkspace(projectId, "workspace-token"))
            .thenReturn(new CollaborationApplicationService.WorkspaceAuthorization(
                userId, project, Instant.parse("2026-07-13T14:00:00Z")
            ));
    }

    private static ProjectMembership member(
        Long memberId,
        Long projectId,
        Long userId,
        Long unitId,
        Long authVersion
    ) {
        return new ProjectMembership(
            memberId, projectId, userId, unitId, ProjectMembership.MemberType.INTERNAL,
            ProjectMembership.Status.ACTIVE, authVersion, 7L, Instant.parse("2026-07-13T08:00:00Z")
        );
    }

    private static PortalDtos.ProjectMember memberResponse() {
        return new PortalDtos.ProjectMember(
            81L, 17L, "张工", "138****8000", "INTERNAL", 301L, "设计院",
            List.of(901L), List.of("参与人"), "ACTIVE", 5L
        );
    }

    private static ProjectRole role(Long id, Long projectId, String code, String name) {
        return new ProjectRole(
            id, projectId, code, name, "外部协同查看", ProjectRole.Type.CUSTOM, ProjectRole.Status.ACTIVE
        );
    }

    private static ProjectUnit unit(Long id, Long projectId, String name, ProjectUnit.Type type) {
        return new ProjectUnit(id, projectId, "UNIT_X", name, type, ProjectUnit.Status.ACTIVE);
    }

    private static String roleJson(String name, String description, String reason) {
        String changeReason = reason == null ? "" : ",\"changeReason\":\"" + reason + "\"";
        return """
            {
              "roleName":"%s",
              "description":"%s",
              "permissions":[{"module":"BIM","action":"VIEW","dataScope":"SHARED"}]%s
            }
            """.formatted(name, description, changeReason);
    }
}
