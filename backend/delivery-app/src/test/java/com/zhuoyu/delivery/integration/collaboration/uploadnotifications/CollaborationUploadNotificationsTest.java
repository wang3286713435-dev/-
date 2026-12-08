package com.zhuoyu.delivery.integration.collaboration.uploadnotifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.stagedupload.ResumableUploadFacade;
import com.zhuoyu.delivery.integration.collaboration.DataHubUnifiedFileCommandGatewayAdapter;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos.ConflictDecisionRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationUploadNotificationsTest {
    private static final Instant NOW = Instant.parse("2026-11-24T08:00:00Z");
    private static final ProjectPermission VIEW = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private static final String ROUTE = "/api/collaboration/projects/844/files-v2/notifications";
    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final CollaborationUploadNotifications notifications = new CollaborationUploadNotifications(jdbc);

    @Test
    void insertionUsesExactAvailableRevisionAndUploaderAndDoesNotReopenReadState() {
        notifications.recordAvailable(81L, 844L, "fixture-session", 2);
        var sql = ArgumentCaptor.forClass(String.class);
        var params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).update(sql.capture(), params.capture());
        assertThat(sql.getValue()).contains(
            "e.state = 'AVAILABLE'", "r.id = e.target_revision_id", "r.file_id = e.target_file_id",
            "r.uploaded_by = s.user_id", "r.source_upload_session_id = CONCAT(s.id, ':', e.id)",
            "s.user_id = :recipient", "s.project_id = :project", "e.entry_ordinal = :ordinal",
            "CONCAT('COLLAB_FILE_UPLOAD_AVAILABLE:', r.id, ':', s.user_id)",
            "ON DUPLICATE KEY UPDATE notification_code = core_notifications.notification_code");
        assertThat(sql.getValue()).doesNotContain("original_name", "object_key", "read_at");
        assertThat(params.getValue().getValue("recipient")).isEqualTo(81L);
        assertThat(params.getValue().getValue("project")).isEqualTo(844L);
        assertThat(params.getValue().getValue("ordinal")).isEqualTo(2);
    }

    @Test
    void unreadTotalIsNotLimitedAndListScopeIsExact() {
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of(new CollaborationUploadNotifications.Item("9007199254740993", "title", "message",
                NOW.toString(), null)));
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(31L);
        var page = notifications.list(81L, 844L, true, 20);
        assertThat(page.items()).hasSize(1);
        assertThat(page.unreadCount()).isEqualTo(31L);
        verify(jdbc).query(contains("recipient_user_id = :recipient"), argThat(
            (SqlParameterSource p) -> p.getValue("project").equals("844") && p.getValue("limit").equals(20)),
            any(RowMapper.class));
        verify(jdbc).queryForObject(argThat((String sql) -> sql.contains("source_ref_id = :project")
            && sql.contains("read_at IS NULL") && !sql.contains("LIMIT")), any(SqlParameterSource.class), eq(Long.class));
    }

    @Test
    void readIsIdempotentButUnknownOrOutsideScopeIsNotFound() {
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(0);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(1L, 0L);
        notifications.markRead(81L, 844L, 91L);
        assertThatThrownBy(() -> notifications.markRead(81L, 845L, 91L))
            .isInstanceOfSatisfying(BusinessException.class, failure -> {
                assertThat(failure.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                assertThat(failure.getCode()).isEqualTo("CORE_NOTIFICATION_NOT_FOUND");
            });
        verify(jdbc, times(2)).update(argThat((String sql) -> sql.contains("read_at IS NULL") && sql.contains("id = :id")
            && sql.contains("recipient_user_id = :recipient") && sql.contains("source_ref_id = :project")),
            any(SqlParameterSource.class));
    }

    @Test
    void globalCoreEndpointsDoNotIncludeOrMutateProjectNotices() {
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(0L);
        var core = new NotificationApplicationService(jdbc);
        core.listMyNotifications(81L, false, 20);
        core.markRead(81L, 1L);
        core.markAllRead(81L);
        String filter = "notification_type <> 'COLLAB_FILE_UPLOAD_AVAILABLE'";
        verify(jdbc).query(contains(filter), any(SqlParameterSource.class), any(RowMapper.class));
        verify(jdbc).queryForObject(contains(filter), any(SqlParameterSource.class), eq(Long.class));
        verify(jdbc, times(2)).update(contains(filter), any(SqlParameterSource.class));
    }

    @Test
    void uploadHookUsesOnlyAvailableFinalizeAndResolvedConflict() {
        var uploads = mock(ResumableUploadFacade.class);
        var hook = mock(CollaborationUploadNotifications.class);
        var adapter = new DataHubUnifiedFileCommandGatewayAdapter(
            null, null, null, uploads, null, null, null, null, null, null, null);
        adapter.setUploadNotifications(hook);
        when(uploads.finalizeEntry(any())).thenReturn(entry("SCANNING"), entry("AVAILABLE"));
        when(uploads.resolveConflict(any())).thenReturn(entry("SKIPPED"), entry("AVAILABLE"));
        adapter.finalizeUploadEntry(81L, 844L, "fixture-session", 1);
        adapter.resolveUploadConflict(81L, 844L, "fixture-session", 1, new ConflictDecisionRequest("SKIP"));
        verifyNoInteractions(hook);
        adapter.finalizeUploadEntry(81L, 844L, "fixture-session", 1);
        adapter.resolveUploadConflict(81L, 844L, "fixture-session", 1, new ConflictDecisionRequest("OVERWRITE"));
        verify(hook, times(2)).recordAvailable(81L, 844L, "fixture-session", 1);
    }

    private static ResumableUploadFacade.UploadEntryView entry(String state) {
        return new ResumableUploadFacade.UploadEntryView(1, "", "private-file.txt", "text/plain",
            state, 1, 1, 1, List.of(1), "fixture-directory");
    }

    @Test
    void employeeRouteHasStableShapeAndRechecksResolvedProjectAndReadAccess() throws Exception {
        var storage = mock(CollaborationUploadNotifications.class);
        var identity = mock(BoundWorkspaceIdentityProvider.class);
        var workspace = mock(WorkspaceAccessService.class);
        when(identity.current()).thenReturn(Optional.of(new BoundWorkspaceIdentityProvider.Identity("web", 81L, 2L)));
        when(workspace.requireBoundAccess("web", 81L, 2L, 844L, VIEW))
            .thenReturn(new WorkspaceAccessContext(9L, 81L, 844L, 11L, MemberType.INTERNAL, 2L, NOW.plusSeconds(90)));
        when(storage.list(81L, 844L, false, 20)).thenReturn(new CollaborationUploadNotifications.Page(
            List.of(new CollaborationUploadNotifications.Item("9007199254740993", "test", "test",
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
