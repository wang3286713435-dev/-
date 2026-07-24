package com.zhuoyu.delivery.mobile.file;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MobileUnifiedFileTicketContractTest {

    @Test
    void freezesMobileNativeTicketRoutesWithoutAWebWorkspaceToken() {
        assertThat(MobileUnifiedFileRoutes.CURRENT_PREVIEW_TICKET)
            .isEqualTo(
                "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/preview-tickets"
            );
        assertThat(MobileUnifiedFileRoutes.CURRENT_DOWNLOAD_TICKET)
            .isEqualTo(
                "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-tickets"
            );
        assertThat(MobileUnifiedFileRoutes.REVISION_PREVIEW_TICKET)
            .contains("/revisions/{revisionId}/preview-tickets");
        assertThat(MobileUnifiedFileRoutes.REVISION_DOWNLOAD_TICKET)
            .contains("/revisions/{revisionId}/download-tickets");
        assertThat(MobileUnifiedFileRoutes.CONTENT)
            .isEqualTo("/api/mobile/v1/file-content/{ticket}");
        assertThat(MobileUnifiedFileRoutes.CURRENT_PREVIEW_TICKET)
            .doesNotContain("workspace");
        assertThat(MobileUnifiedFileRoutes.CONTENT)
            .doesNotContain("workspace", "bucket", "object");
    }

    @Test
    void consumesTheSharedOpaqueFileAccessTicketDto() {
        var ticket = new UnifiedFileDtos.FileAccessTicket(
            "503",
            "lfh_file_opaque",
            "rvh_revision_opaque",
            FileAction.PREVIEW,
            "/api/mobile/v1/file-content/fah_opaque",
            "2026-07-24T00:05:00Z",
            true
        );

        assertThat(ticket.fileId()).isEqualTo("lfh_file_opaque");
        assertThat(ticket.revisionId()).isEqualTo("rvh_revision_opaque");
        assertThat(ticket.contentPath()).startsWith("/api/");
        assertThat(ticket.contentPath()).doesNotContain("bucket", "object", "Volumes");
        assertThat(Arrays.stream(
            UnifiedFileDtos.FileAccessTicket.class.getRecordComponents()
        ).map(RecordComponent::getName)).containsExactly(
            "projectId",
            "fileId",
            "revisionId",
            "action",
            "contentPath",
            "expiresAt",
            "rangeSupported"
        );
    }
}
