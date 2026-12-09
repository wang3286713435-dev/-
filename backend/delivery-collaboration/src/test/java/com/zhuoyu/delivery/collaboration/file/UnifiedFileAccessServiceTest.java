package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetAccessService;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UnifiedFileAccessServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String FILE_ID = "lfh_6f0d5363-5487-4dd7-bf95-6d0700d78bc4";
    private static final String REVISION_ID = "lrh_" + "a".repeat(64);
    private static final String WORKSPACE_TOKEN = "workspace-token";

    private UnifiedFileQueryService queryService;
    private UnifiedFileAccessTargetGateway targetGateway;
    private AssetAccessService assetAccess;
    private UnifiedFileAccessService service;

    @BeforeEach
    void setUp() {
        queryService = mock(UnifiedFileQueryService.class);
        targetGateway = mock(UnifiedFileAccessTargetGateway.class);
        assetAccess = mock(AssetAccessService.class);
        service = new UnifiedFileAccessService(queryService, targetGateway, assetAccess);
    }

    @Test
    void currentPreviewUsesOpaqueIdentityAndIssuesCurrentTicket() {
        when(queryService.detail(PROJECT_ID, WORKSPACE_TOKEN, FILE_ID))
            .thenReturn(detail("OBJECT_STORED", Set.of(
                FileAction.VIEW,
                FileAction.PREVIEW,
                FileAction.DOWNLOAD
            )));
        when(targetGateway.resolveCurrent(PROJECT_ID, FILE_ID)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                PROJECT_ID,
                FILE_ID,
                REVISION_ID,
                88L,
                12L
            )
        );
        when(assetAccess.issueCurrent(
            PROJECT_ID,
            88L,
            12L,
            AssetAccessSession.Action.PREVIEW,
            WORKSPACE_TOKEN
        )).thenReturn(new AssetAccessService.IssuedTicket(
            "opaque-content-handle",
            Instant.parse("2026-07-24T10:05:00Z")
        ));

        UnifiedFileDtos.FileAccessTicket ticket = service.issueCurrent(
            PROJECT_ID,
            FILE_ID,
            FileAction.PREVIEW,
            WORKSPACE_TOKEN
        );

        assertThat(ticket.projectId()).isEqualTo("503");
        assertThat(ticket.fileId()).isEqualTo(FILE_ID);
        assertThat(ticket.revisionId()).isEqualTo(REVISION_ID);
        assertThat(ticket.action()).isEqualTo(FileAction.PREVIEW);
        assertThat(ticket.contentPath())
            .isEqualTo("/api/collaboration/asset-content/opaque-content-handle");
        assertThat(ticket.expiresAt()).isEqualTo("2026-07-24T10:05:00Z");
        assertThat(ticket.rangeSupported()).isTrue();
        verify(assetAccess).issueCurrent(
            PROJECT_ID,
            88L,
            12L,
            AssetAccessSession.Action.PREVIEW,
            WORKSPACE_TOKEN
        );
        verify(assetAccess, never()).issueRevision(
            PROJECT_ID,
            88L,
            12L,
            AssetAccessSession.Action.PREVIEW,
            WORKSPACE_TOKEN
        );
    }

    @Test
    void explicitRevisionMustResolveToTheRequestedOpaqueIdentity() {
        when(queryService.detail(PROJECT_ID, WORKSPACE_TOKEN, FILE_ID))
            .thenReturn(detail("OBJECT_STORED", Set.of(FileAction.VIEW, FileAction.DOWNLOAD)));
        when(targetGateway.resolveRevision(PROJECT_ID, FILE_ID, REVISION_ID)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                PROJECT_ID,
                FILE_ID,
                "lrh_" + "b".repeat(64),
                88L,
                12L
            )
        );

        assertThatThrownBy(() -> service.issueRevision(
            PROJECT_ID,
            FILE_ID,
            REVISION_ID,
            FileAction.DOWNLOAD,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_ACCESS_TARGET_CHANGED");

        verify(assetAccess, never()).issueRevision(
            PROJECT_ID,
            88L,
            12L,
            AssetAccessSession.Action.DOWNLOAD,
            WORKSPACE_TOKEN
        );
    }

    @Test
    void currentRevisionChangeDuringTicketIssuanceFailsClosed() {
        String changedRevisionId = "lrh_" + "b".repeat(64);
        when(queryService.detail(PROJECT_ID, WORKSPACE_TOKEN, FILE_ID))
            .thenReturn(detail("OBJECT_STORED", Set.of(FileAction.VIEW, FileAction.PREVIEW)));
        when(targetGateway.resolveCurrent(PROJECT_ID, FILE_ID)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                PROJECT_ID,
                FILE_ID,
                changedRevisionId,
                88L,
                13L
            )
        );

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID,
            FILE_ID,
            FileAction.PREVIEW,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_ACCESS_TARGET_CHANGED");

        verify(assetAccess, never()).issueCurrent(
            PROJECT_ID,
            88L,
            13L,
            AssetAccessSession.Action.PREVIEW,
            WORKSPACE_TOKEN
        );
    }

    @Test
    void nasOnlyAndRepairRequiredNeverCreateAccessTickets() {
        when(queryService.detail(PROJECT_ID, WORKSPACE_TOKEN, FILE_ID))
            .thenReturn(detail("NAS_ONLY", Set.of(FileAction.VIEW)));

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID,
            FILE_ID,
            FileAction.PREVIEW,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_NOT_OBJECTIFIED");

        when(queryService.detail(PROJECT_ID, WORKSPACE_TOKEN, FILE_ID))
            .thenReturn(detail("NAS_READ_ONLY", Set.of(FileAction.VIEW, FileAction.PREVIEW, FileAction.DOWNLOAD)));

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID,
            FILE_ID,
            FileAction.PREVIEW,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_NOT_OBJECTIFIED");

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID,
            FILE_ID,
            FileAction.DOWNLOAD,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_NOT_OBJECTIFIED");

        assertThatThrownBy(() -> service.issueRevision(
            PROJECT_ID,
            FILE_ID,
            REVISION_ID,
            FileAction.PREVIEW,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_NOT_OBJECTIFIED");

        assertThatThrownBy(() -> service.issueRevision(
            PROJECT_ID,
            FILE_ID,
            REVISION_ID,
            FileAction.DOWNLOAD,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_NOT_OBJECTIFIED");

        when(queryService.detail(PROJECT_ID, WORKSPACE_TOKEN, FILE_ID))
            .thenReturn(detail("OBJECT_REPAIR_REQUIRED", Set.of(FileAction.VIEW)));

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID,
            FILE_ID,
            FileAction.DOWNLOAD,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_OBJECT_REPAIR_REQUIRED");

        verify(targetGateway, never()).resolveCurrent(PROJECT_ID, FILE_ID);
    }

    @Test
    void unsupportedOrUnavailableActionFailsBeforeOpaqueResolution() {
        when(queryService.detail(PROJECT_ID, WORKSPACE_TOKEN, FILE_ID))
            .thenReturn(detail("OBJECT_STORED", Set.of(FileAction.VIEW)));

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID,
            FILE_ID,
            FileAction.PREVIEW,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_ACTION_FORBIDDEN");

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID,
            FILE_ID,
            FileAction.MOVE,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_ACCESS_CONTEXT_INVALID");

        verify(targetGateway, never()).resolveCurrent(PROJECT_ID, FILE_ID);
    }

    private static UnifiedFileDtos.FileDetail detail(
        String storageState,
        Set<FileAction> allowedActions
    ) {
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    "ldh_root",
                    null,
                    FILE_ID,
                    REVISION_ID,
                    null,
                    null,
                    null,
                    null
                ),
                "FILE",
                "ACTIVE",
                storageState,
                allowedActions
            ),
            "结构模型.ifc",
            "ifc",
            "application/octet-stream",
            "MODEL",
            1024L,
            2,
            "V2",
            "STRUCTURE",
            null,
            "2026-07-24T10:00:00Z",
            "2026-07-24T10:00:00Z",
            "张工",
            "张工",
            "项目根目录",
            "AVAILABLE",
            "READY"
        );
    }
}
