package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.core.io.ByteArrayResource;

class UnifiedFileCommandServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String TOKEN = "workspace-token";
    private WorkspaceAccessService workspaceAccess;
    private UnifiedFileCommandGateway gateway;
    private UnifiedFileCommandService service;
    private WorkspaceAccessContext context;

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        gateway = mock(UnifiedFileCommandGateway.class);
        service = new UnifiedFileCommandService(workspaceAccess, gateway);
        context = new WorkspaceAccessContext(
            101L, 7L, PROJECT_ID, 81L, ProjectMembership.MemberType.INTERNAL,
            4L, Instant.parse("2026-08-16T00:00:00Z")
        );
    }

    @Test
    void createDirectoryRevalidatesWorkspacePermissionThenDelegatesWithAuthenticatedUser() {
        ProjectPermission permission = permission(FileAction.CREATE_DIR);
        var request = new UnifiedFileCommandDtos.CreateDirectoryRequest("ldh_parent", "图纸", 4L);
        var expected = result(FileAction.CREATE_DIR, "cdh_created", null);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, permission)).thenReturn(context);
        when(gateway.createDirectory(7L, PROJECT_ID, "mkdir-001", request)).thenReturn(expected);

        assertThat(service.createDirectory(PROJECT_ID, TOKEN, "mkdir-001", request))
            .isEqualTo(expected);

        InOrder order = inOrder(workspaceAccess, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, permission);
        order.verify(gateway).createDirectory(7L, PROJECT_ID, "mkdir-001", request);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
    }

    @Test
    void moveFileUsesExactMovePermissionAndNeverTrustsAClientUserId() {
        ProjectPermission permission = permission(FileAction.MOVE);
        var request = new UnifiedFileCommandDtos.MoveRequest("cdh_target", 8L, 3L);
        var expected = result(FileAction.MOVE, null, "cfh_00000000-0000-0000-0000-000000000001");
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, permission)).thenReturn(context);
        when(gateway.moveFile(7L, PROJECT_ID, "cfh_file", request)).thenReturn(expected);

        assertThat(service.moveFile(PROJECT_ID, TOKEN, "cfh_file", request)).isEqualTo(expected);
    }

    @Test
    void uploadPartRechecksUploadPermissionBeforeEveryPart() {
        ProjectPermission permission = permission(FileAction.UPLOAD);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, permission)).thenReturn(context);
        byte[] bytes = new byte[] {1, 2, 3};
        var expected = new UnifiedFileCommandDtos.UploadPart(1, 3L, false, "UPLOADING");
        when(gateway.storeUploadPart(
            eq(7L), eq(PROJECT_ID), eq("upload-session"), eq(1), eq(1), eq("sha256"),
            eq("application/pdf"), eq(3L), any()
        )).thenReturn(expected);

        assertThat(service.storeUploadPart(
            PROJECT_ID, TOKEN, "upload-session", 1, 1, "sha256",
            "application/pdf", 3L, new java.io.ByteArrayInputStream(bytes)
        )).isEqualTo(expected);
    }

    @Test
    void changesUsesViewPermissionAndReturnsOnlyProjectBoundEvents() {
        ProjectPermission permission = permission(FileAction.VIEW);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, permission)).thenReturn(context);
        var expected = new UnifiedFileCommandDtos.ProjectChanges(
            java.util.List.of(), "opaque-cursor", "2026-08-16T01:00:00Z", false, false
        );
        when(gateway.changes(7L, PROJECT_ID, null, 50)).thenReturn(expected);

        assertThat(service.changes(PROJECT_ID, TOKEN, null, 50)).isEqualTo(expected);
        InOrder order = inOrder(workspaceAccess, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, permission);
        order.verify(gateway).changes(7L, PROJECT_ID, null, 50);
    }

    @Test
    void zipContentRevalidatesZipPermissionForEveryRangeRequest() {
        ProjectPermission permission = permission(FileAction.ZIP);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, permission)).thenReturn(context);
        var expected = new UnifiedFileCommandGateway.ZipContent(
            new ByteArrayResource(new byte[] {1, 2}), "application/zip", 20L, 5L, 2L
        );
        when(gateway.openZipContent(7L, PROJECT_ID, "opaque-ticket", "bytes=5-6"))
            .thenReturn(expected);

        assertThat(service.openZipContent(
            PROJECT_ID, TOKEN, "opaque-ticket", "bytes=5-6"
        )).isSameAs(expected);

        InOrder order = inOrder(workspaceAccess, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, permission);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
        order.verify(gateway).openZipContent(7L, PROJECT_ID, "opaque-ticket", "bytes=5-6");
    }

    @Test
    void cancelTaskRevalidatesTheOriginalTaskActionInsteadOfViewOnly() {
        ProjectPermission view = permission(FileAction.VIEW);
        ProjectPermission trash = permission(FileAction.TRASH);
        var request = new UnifiedFileCommandDtos.CancelTaskRequest(3L);
        var expected = task("BATCH", "CANCELLED");
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, view)).thenReturn(context);
        when(gateway.requiredActionForTask(7L, PROJECT_ID, "task-opaque"))
            .thenReturn(FileAction.TRASH);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, trash)).thenReturn(context);
        when(gateway.cancelTask(7L, PROJECT_ID, "task-opaque", request))
            .thenReturn(expected);

        assertThat(service.cancelTask(PROJECT_ID, TOKEN, "task-opaque", request))
            .isEqualTo(expected);

        InOrder order = inOrder(workspaceAccess, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, view);
        order.verify(gateway).requiredActionForTask(7L, PROJECT_ID, "task-opaque");
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, trash);
        order.verify(gateway).cancelTask(7L, PROJECT_ID, "task-opaque", request);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
    }

    private static ProjectPermission permission(FileAction action) {
        return new ProjectPermission("FILE", action.name(), DataScope.PROJECT);
    }

    private static UnifiedFileCommandDtos.CommandResult result(
        FileAction action,
        String directoryId,
        String fileId
    ) {
        return new UnifiedFileCommandDtos.CommandResult(
            "503",
            action,
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    directoryId, null, fileId, null, null, null, null, null
                ),
                fileId == null ? "DIRECTORY" : "FILE",
                "ACTIVE",
                fileId == null ? "NOT_APPLICABLE" : "OBJECT_STORED",
                java.util.Set.of(FileAction.VIEW),
                5L
            ),
            "结果",
            "SUCCEEDED"
        );
    }

    private static UnifiedFileCommandDtos.FileTask task(String type, String state) {
        return new UnifiedFileCommandDtos.FileTask(
            "503", "task-opaque", type, state, 1, 0, 0,
            1L, 0L, false, null, 3L, null, java.util.List.of(), java.util.List.of()
        );
    }
}
