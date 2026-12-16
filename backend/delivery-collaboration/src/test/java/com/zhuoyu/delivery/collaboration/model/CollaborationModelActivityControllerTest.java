package com.zhuoyu.delivery.collaboration.model;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationModelActivityControllerTest {
    private static final String PATH = "/api/collaboration/projects/842/bim-lw/activity";
    private static final Instant NOW = Instant.parse("2026-11-26T06:00:00Z");
    private static final ProjectPermission BIM = new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission FILE = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private final BoundWorkspaceIdentityProvider identity = mock(BoundWorkspaceIdentityProvider.class);
    private final WorkspaceAccessService access = mock(WorkspaceAccessService.class);
    private final CollaborationModelActivityGateway activities = mock(CollaborationModelActivityGateway.class);

    @Test
    void onlyBoundEmployeeAndExactProjectCanReadActivityUsingStableWireContract() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new CollaborationModelActivityController(identity, access, activities))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(identity.current()).thenReturn(Optional.empty());
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        verifyNoInteractions(activities);
        when(identity.current()).thenReturn(Optional.of(new BoundWorkspaceIdentityProvider.Identity("root", 81L, 2L)));
        when(access.requireBoundAccess("root", 81L, 2L, 842L, BIM))
            .thenReturn(new WorkspaceAccessContext(9L, 81L, 505L, 11L, MemberType.INTERNAL, 2L, NOW));
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        verifyNoInteractions(activities);
        when(access.requireBoundAccess("root", 81L, 2L, 842L, BIM))
            .thenReturn(new WorkspaceAccessContext(9L, 81L, 842L, 11L, MemberType.INTERNAL, 2L, NOW));
        when(activities.list(81L, 842L, 20)).thenReturn(new CollaborationModelActivityGateway.Page("842",
            List.of(new CollaborationModelActivityGateway.Item("bimact_test", "RUNNING", "title", "message", NOW.toString(), null))));
        mvc.perform(get(PATH).param("limit", "80"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.projectId").value("842"))
            .andExpect(jsonPath("$.data.items[0].status").value("RUNNING"))
            .andExpect(jsonPath("$.data.items[0].updatedAt").value("2026-11-26T06:00:00Z"))
            .andExpect(jsonPath("$.data.items[0].progressPercent").value(org.hamcrest.Matchers.nullValue()));
        verify(activities).list(81L, 842L, 20);
    }

    @Test
    void fileOnlyMemberFallsBackToFileQueueFeed() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new CollaborationModelActivityController(identity, access, activities))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(identity.current()).thenReturn(Optional.of(new BoundWorkspaceIdentityProvider.Identity("root", 81L, 2L)));
        when(access.requireBoundAccess("root", 81L, 2L, 842L, BIM))
            .thenThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
                "CORE_PROJECT_PERMISSION_FORBIDDEN", "Forbidden", org.springframework.http.HttpStatus.FORBIDDEN));
        when(access.requireBoundAccess("root", 81L, 2L, 842L, FILE))
            .thenReturn(new WorkspaceAccessContext(9L, 81L, 842L, 11L, MemberType.INTERNAL, 2L, NOW));
        when(activities.listFileQueue(81L, 842L, 20)).thenReturn(new CollaborationModelActivityGateway.Page("842",
            List.of(new CollaborationModelActivityGateway.Item("fup_s1:1", "RUNNING", "model.ifc（文件上传中）", "已接收 1 / 2 个分片", NOW.toString(), 50))));

        mvc.perform(get(PATH))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].id").value("fup_s1:1"))
            .andExpect(jsonPath("$.data.items[0].status").value("RUNNING"));
        verify(activities).listFileQueue(81L, 842L, 20);
    }
}
