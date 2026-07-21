package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.FileResourceResponse;
import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AuthoritativeSharedFileGatewayTest {

    @Test
    void combinesMaskedFileSummaryWithCurrentReadyBusinessRevision() {
        var files = mock(FileResourceApplicationService.class);
        var revisions = mock(RevisionPreviewSourceService.class);
        var gateway = new AuthoritativeSharedFileGateway(files, revisions);
        when(files.list(503L, null)).thenReturn(List.of(
            file(88L, 503L, "model.ifc", "MODEL", 2048L),
            file(89L, 503L, "minutes.pdf", "DOCUMENT", 1024L)
        ));
        when(revisions.resolveCurrent(503L, 88L)).thenReturn(Optional.of(source(503L, 88L, 12L)));
        when(revisions.resolveCurrent(503L, 89L)).thenReturn(Optional.empty());

        assertThat(gateway.findByProjectId(503L)).containsExactly(
            new SharedFileGateway.FileResource(
                503L, 88L, "model.ifc", "MODEL", "application/octet-stream", 2048L, 12L
            ),
            new SharedFileGateway.FileResource(
                503L, 89L, "minutes.pdf", "DOCUMENT", "application/pdf", 1024L, null
            )
        );
    }

    @Test
    void mismatchedRevisionSourceFailsClosedInsteadOfAttachingAnotherFilesRevision() {
        var files = mock(FileResourceApplicationService.class);
        var revisions = mock(RevisionPreviewSourceService.class);
        var gateway = new AuthoritativeSharedFileGateway(files, revisions);
        when(files.list(503L, null)).thenReturn(List.of(
            file(88L, 503L, "model.ifc", "MODEL", 2048L)
        ));
        when(revisions.resolveCurrent(503L, 88L)).thenReturn(Optional.of(source(999L, 88L, 12L)));

        assertThatThrownBy(() -> gateway.findByProjectId(503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    private static FileResourceResponse file(
        Long fileId,
        Long projectId,
        String name,
        String kind,
        Long size
    ) {
        return new FileResourceResponse(
            fileId,
            "asset-" + fileId,
            projectId,
            name,
            kind,
            name.endsWith(".pdf") ? "application/pdf" : "application/octet-stream",
            size,
            null,
            null,
            null,
            "V1",
            "PROCESSED",
            Instant.parse("2026-07-22T01:00:00Z")
        );
    }

    private static RevisionPreviewSourceService.RevisionPreviewSource source(
        Long projectId,
        Long fileId,
        Long revisionId
    ) {
        return new RevisionPreviewSourceService.RevisionPreviewSource(
            projectId,
            fileId,
            revisionId,
            22L,
            32L,
            "abc",
            "application/octet-stream",
            2048L,
            Instant.parse("2026-07-22T01:00:00Z")
        );
    }
}
