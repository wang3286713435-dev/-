package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryInternalDownloadService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CollaborationFileDeliveryServiceTest {

    @Test
    void rechecksWorkspaceDownloadAndPinsTheOpaqueCurrentRevision() {
        WorkspaceAccessService workspace = mock(WorkspaceAccessService.class);
        UnifiedFileQueryGateway query = mock(UnifiedFileQueryGateway.class);
        UnifiedFileAccessTargetGateway targets = mock(UnifiedFileAccessTargetGateway.class);
        FileDeliveryInternalDownloadService downloads =
            mock(FileDeliveryInternalDownloadService.class);
        WorkspaceAccessContext context = new WorkspaceAccessContext(
            31L, 42L, 503L, 51L, ProjectMembership.MemberType.INTERNAL, 3L,
            Instant.parse("2026-08-12T01:00:00Z")
        );
        ProjectPermission permission = new ProjectPermission(
            "FILE", "DOWNLOAD", DataScope.PROJECT
        );
        when(workspace.requireAccess(503L, "workspace", permission)).thenReturn(context);
        when(query.detail(503L, "lfh_file")).thenReturn(detail());
        when(targets.resolveCurrent(503L, "lfh_file")).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                503L, "lfh_file", "lrh_revision", 61L, 71L
            )
        );
        FileDeliveryDtos.AuthenticatedDownloadSession expected =
            new FileDeliveryDtos.AuthenticatedDownloadSession(
                "session", "503", "lfh_file", "lrh_revision", "a".repeat(64),
                "https://cos.example.test/download", "2026-08-12T00:05:00Z",
                true, true, "COLLAB", true
            );
        when(downloads.issue(any())).thenReturn(expected);
        CollaborationFileDeliveryService service = new CollaborationFileDeliveryService(
            workspace, query, targets, downloads
        );

        assertThat(service.createDownloadSession(
            503L, "lfh_file", "workspace", "request-key-001"
        )).isSameAs(expected);
        verify(workspace).requireResourceProject(context, 503L);
        verify(downloads).issue(org.mockito.ArgumentMatchers.argThat(command ->
            command.projectId() == 503L
                && command.fileId() == 61L
                && command.revisionId() == 71L
                && command.userId() == 42L
                && "COLLAB".equals(command.sourceClient())
        ));
    }

    private static UnifiedFileDtos.FileDetail detail() {
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    null, null, "lfh_file", "lrh_revision", null, null, null, null
                ),
                "FILE", "ACTIVE", "OBJECT_STORED",
                Set.of(FileAction.VIEW, FileAction.DOWNLOAD)
            ),
            "handover.pdf", "pdf", "application/pdf", "DOCUMENT", 4096L,
            1, "V1", null, null, null, null, null, null,
            "Project root", "AVAILABLE", "NOT_APPLICABLE"
        );
    }
}
