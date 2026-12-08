package com.zhuoyu.delivery.integration.collaboration.modelevents;

import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationModelActivityTest {
    private static final String PATH = "/api/collaboration/projects/842/bim-lw/activity";
    private static final Instant NOW = Instant.parse("2026-11-26T06:00:00Z");
    private static final ProjectPermission BIM = new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private final BoundWorkspaceIdentityProvider identity = mock(BoundWorkspaceIdentityProvider.class);
    private final WorkspaceAccessService access = mock(WorkspaceAccessService.class);
    private final CollaborationModelActivity activities = mock(CollaborationModelActivity.class);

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
        when(activities.list(81L, 842L, 20)).thenReturn(new CollaborationModelActivity.Page("842",
            List.of(new CollaborationModelActivity.Item("bimact_test", "RUNNING", "title", "message", NOW.toString(), null))));
        mvc.perform(get(PATH).param("limit", "80"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.projectId").value("842"))
            .andExpect(jsonPath("$.data.items[0].status").value("RUNNING"))
            .andExpect(jsonPath("$.data.items[0].updatedAt").value("2026-11-26T06:00:00Z"))
            .andExpect(jsonPath("$.data.items[0].progressPercent").value(org.hamcrest.Matchers.nullValue()));
        verify(activities).list(81L, 842L, 20);
    }

    @Test
    void activityUsesGenericTextAndNeverInventsProgressForNonReadyStates() {
        String key = "fixture/internal-filename.ifc";
        var date = Timestamp.from(NOW);
        var running = CollaborationModelActivity.item(81, 842, key, "RUNNING", date, 1525);
        var failed = CollaborationModelActivity.item(81, 842, key, "FINAL_FAILED", date, 10000);
        assertThat(running.progressPercent()).isEqualTo(15);
        assertThat(failed.progressPercent()).isNull();
        assertThat(failed.id()).isEqualTo(running.id()).startsWith("bimact_").doesNotContain(key);
        assertThat(failed.title()).doesNotContain("ifc");
        assertThat(failed.message()).doesNotContain("ifc");
        assertThat(CollaborationModelActivity.item(82, 842, key, "RUNNING", date, null).id()).isNotEqualTo(running.id());
        assertThat(CollaborationModelActivity.item(81, 844, key, "RUNNING", date, null).id()).isNotEqualTo(running.id());
        assertThat(CollaborationModelActivity.item(81, 842, key, "READY", date, 10000).progressPercent()).isEqualTo(100);
    }
}
