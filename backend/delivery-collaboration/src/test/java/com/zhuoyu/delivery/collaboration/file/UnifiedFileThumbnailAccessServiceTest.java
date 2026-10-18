package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailAccessCoordinator;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailTarget;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.shared.contract.file.FileThumbnailSource;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.EnumSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UnifiedFileThumbnailAccessServiceTest {

    private final UnifiedFileQueryService queries = mock(UnifiedFileQueryService.class);
    private final UnifiedFileAccessTargetGateway targets =
        mock(UnifiedFileAccessTargetGateway.class);
    private final WorkspaceAccessService workspace = mock(WorkspaceAccessService.class);
    private final FileThumbnailAccessCoordinator coordinator =
        mock(FileThumbnailAccessCoordinator.class);
    private UnifiedFileThumbnailAccessService service;

    @BeforeEach
    void setUp() {
        service = new UnifiedFileThumbnailAccessService(
            queries, targets, workspace, coordinator
        );
        when(workspace.requireAccess(any(), any(), any())).thenReturn(context());
    }

    @Test
    void issuesAProjectScopedTicketFromTheCurrentRevisionSummary() {
        when(queries.detail(503L, "workspace", "lfh_file")).thenReturn(detail(false));
        when(targets.resolveCurrent(503L, "lfh_file")).thenReturn(target());
        when(coordinator.issue(any())).thenReturn(new FileThumbnailAccessCoordinator
            .IssuedThumbnailTicket("opaque", internalTarget(), Instant.parse("2026-08-17T12:05:00Z")));

        UnifiedFileDtos.ThumbnailAccessTicket ticket = service.issue(
            503L, "lfh_file", "workspace"
        );

        assertThat(ticket.revisionId()).isEqualTo("lrh_revision");
        assertThat(ticket.contentPath()).isEqualTo(
            "/api/collaboration/projects/503/files-v2/files/lfh_file/thumbnail-content/opaque"
        );
        verify(coordinator).issue(any(FileThumbnailAccessCoordinator.IssueRequest.class));
        verify(workspace).requireAccess(
            503L, "workspace", new ProjectPermission("FILE", "PREVIEW", DataScope.PROJECT)
        );
    }

    @Test
    void refusesATicketWhenTheEffectiveProjectRoleCannotPreview() {
        when(workspace.requireAccess(any(), any(), any())).thenThrow(new BusinessException(
            "COLLABORATION_PERMISSION_DENIED", "当前项目角色无权预览该文件",
            org.springframework.http.HttpStatus.FORBIDDEN
        ));

        assertThatThrownBy(() -> service.issue(503L, "lfh_file", "workspace"))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("COLLABORATION_PERMISSION_DENIED")
            );
    }

    @Test
    void refusesCrossProjectOrOpaqueRevisionDrift() {
        when(queries.detail(503L, "workspace", "lfh_file")).thenReturn(detail(true));
        when(targets.resolveCurrent(503L, "lfh_file")).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                505L, "lfh_file", "lrh_revision", 41L, 71L
            )
        );

        assertThatThrownBy(() -> service.issue(503L, "lfh_file", "workspace"))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("FILE_THUMBNAIL_VERSION_CHANGED")
            );
    }

    private static WorkspaceAccessContext context() {
        return new WorkspaceAccessContext(
            8L, 42L, 503L, 9L, ProjectMembership.MemberType.INTERNAL,
            3L, Instant.parse("2026-08-17T13:00:00Z")
        );
    }

    private static UnifiedFileAccessTargetGateway.ResolvedTarget target() {
        return new UnifiedFileAccessTargetGateway.ResolvedTarget(
            503L, "lfh_file", "lrh_revision", 41L, 71L
        );
    }

    private static FileThumbnailTarget internalTarget() {
        return new FileThumbnailTarget(
            503L, 41L, 71L, 81L, 91L, FileThumbnailSource.BIM_LIGHTWEIGHT,
            101L, "image/png", "a".repeat(64), 512L, 320, 180,
            Instant.parse("2026-08-17T12:00:00Z")
        );
    }

    private static UnifiedFileDtos.FileDetail detail(boolean preview) {
        EnumSet<FileAction> actions = EnumSet.of(FileAction.VIEW);
        if (preview) {
            actions.add(FileAction.PREVIEW);
        }
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    "ldh_root", null, "lfh_file", "lrh_revision",
                    null, null, null, null
                ),
                "FILE", "ACTIVE", "OBJECT_STORED", FileAvailabilityReason.AVAILABLE,
                actions, 1L
            ),
            "model.ifc", "ifc", "application/ifc", "MODEL", 512L, 1, "V1",
            null, null, null, null, null, null, "项目根目录", "AVAILABLE", "READY",
            new UnifiedFileDtos.ThumbnailSummary(
                FileThumbnailSource.BIM_LIGHTWEIGHT, "lrh_revision", "image/png",
                320, 180, "2026-08-17T12:00:00Z"
            )
        );
    }
}
