package com.zhuoyu.delivery.collaboration.file;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationUploadNotificationsControllerTest {
    private static final Instant NOW = Instant.parse("2026-11-24T08:00:00Z");
    private static final ProjectPermission VIEW = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private static final String ROUTE = "/api/collaboration/projects/844/files-v2/notifications";

    @Test
    void employeeRouteHasStableShapeAndRechecksResolvedProjectAndReadAccess() throws Exception {
        var storage = mock(CollaborationUploadNotificationsGateway.class);
        var identity = mock(BoundWorkspaceIdentityProvider.class);
        var workspace = mock(WorkspaceAccessService.class);
        when(identity.current()).thenReturn(Optional.of(new BoundWorkspaceIdentityProvider.Identity("web", 81L, 2L)));
        when(workspace.requireBoundAccess("web", 81L, 2L, 844L, VIEW))
            .thenReturn(new WorkspaceAccessContext(9L, 81L, 844L, 11L, MemberType.INTERNAL, 2L, NOW.plusSeconds(90)));
        when(storage.list(81L, 844L, false, 20)).thenReturn(new CollaborationUploadNotificationsGateway.Page(
            List.of(new CollaborationUploadNotificationsGateway.Item("9007199254740993", "test", "test",
                NOW.toString(), null)), 2));
        when(storage.unreadCount(81L, 844L)).thenReturn(2L);
        var mvc = MockMvcBuilders.standaloneSetup(new CollaborationUploadNotificationsController(
            identity, workspace, storage)).setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get(ROUTE)).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.items[0].id").value("9007199254740993"))
            .andExpect(jsonPath("$.data.items[0].readAt").value(org.hamcrest.Matchers.nullValue()))
            .andExpect(jsonPath("$.data.unreadCount").value(2));
        mvc.perform(get(ROUTE + "/unread-count")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.unreadCount").value(2));
        mvc.perform(patch(ROUTE + "/9:read")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
        verify(storage).list(81L, 844L, false, 20);
        verify(storage).unreadCount(81L, 844L);
        verify(storage).markRead(81L, 844L, 9L);
        when(workspace.requireBoundAccess("web", 81L, 2L, 844L, VIEW))
            .thenThrow(new BusinessException("COLLAB_SESSION_EXPIRED", "not a member", HttpStatus.UNAUTHORIZED));
        mvc.perform(get(ROUTE)).andExpect(status().isUnauthorized());
        when(identity.current()).thenReturn(Optional.empty());
        mvc.perform(patch(ROUTE + "/9:read")).andExpect(status().isUnauthorized());
        verifyNoMoreInteractions(storage);
    }
}
