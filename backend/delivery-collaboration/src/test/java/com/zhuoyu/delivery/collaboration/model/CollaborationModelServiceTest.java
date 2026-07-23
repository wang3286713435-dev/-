package com.zhuoyu.delivery.collaboration.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerBootstrapResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionGrant;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionRequest;
import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetAccessService;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectOwnerActionGuard;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

class CollaborationModelServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String TOKEN = "workspace-token";
    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission BIM_UPLOAD_VERSION =
        new ProjectPermission("BIM", "UPLOAD_VERSION", DataScope.PROJECT);
    private static final ProjectPermission BIM_DOWNLOAD =
        new ProjectPermission("BIM", "DOWNLOAD", DataScope.PROJECT);
    private static final ProjectPermission BIM_MOVE_NODE =
        new ProjectPermission("BIM", "MOVE_NODE", DataScope.PROJECT);
    private static final ProjectPermission BIM_ARCHIVE =
        new ProjectPermission("BIM", "ARCHIVE", DataScope.PROJECT);
    private static final ProjectPermission BIM_RESTORE =
        new ProjectPermission("BIM", "RESTORE", DataScope.PROJECT);

    private WorkspaceAccessService workspaceAccess;
    private CollaborationModelGateway gateway;
    private ProjectOwnerActionGuard ownerGuard;
    private CollaborationApplicationService collaboration;
    private AssetAccessService assetAccess;
    private CollaborationModelService service;
    private WorkspaceAccessContext context;

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        gateway = mock(CollaborationModelGateway.class);
        ownerGuard = mock(ProjectOwnerActionGuard.class);
        collaboration = mock(CollaborationApplicationService.class);
        assetAccess = mock(AssetAccessService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<CollaborationModelGateway> gatewayProvider = mock(ObjectProvider.class);
        when(gatewayProvider.getIfUnique()).thenReturn(gateway);
        context = new WorkspaceAccessContext(
            71L,
            7L,
            PROJECT_ID,
            91L,
            ProjectMembership.MemberType.INTERNAL,
            3L,
            Instant.parse("2026-07-22T12:00:00Z")
        );
        service = new CollaborationModelService(
            workspaceAccess,
            ownerGuard,
            gatewayProvider,
            collaboration,
            assetAccess
        );
    }

    @Test
    void listsCurrentReadyAndLatestUploadedAsDistinctAuthoritativeRevisions() {
        var currentReady = identity(101L);
        var latestUploaded = identity(102L);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModels(PROJECT_ID)).thenReturn(List.of(new CollaborationModelGateway.ModelRecord(
            PROJECT_ID,
            31L,
            41L,
            "B2 结构模型",
            61L,
            currentReady,
            latestUploaded,
            false
        )));

        var result = service.listModels(PROJECT_ID, TOKEN);

        assertThat(result).singleElement().satisfies(model -> {
            assertThat(model.modelId()).isEqualTo(41L);
            assertThat(model.currentReadyRevisionId()).isEqualTo(101L);
            assertThat(model.latestUploadedRevisionId()).isEqualTo(102L);
        });
        verify(workspaceAccess, times(3)).requireResourceProject(context, PROJECT_ID);
    }

    @Test
    void rejectsDetailWhenAuthoritativeModelDoesNotMatchRequestedModel() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(
            new CollaborationModelGateway.ModelRecord(
                PROJECT_ID, 31L, 42L, "其他模型", null, null, null, false
            )
        ));

        assertThatThrownBy(() -> service.getModel(PROJECT_ID, 41L, TOKEN))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .hasMessage("目标资源不存在或已无权访问");
    }

    @Test
    void listsOnlyRevisionsBoundToTheRequestedAuthoritativeModelAndFile() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevisions(PROJECT_ID, 41L)).thenReturn(List.of(revision(101L, "READY")));

        var result = service.listVersions(PROJECT_ID, 41L, TOKEN);

        assertThat(result).singleElement().satisfies(revision -> {
            assertThat(revision.revisionId()).isEqualTo(101L);
            assertThat(revision.versionLabel()).isEqualTo("V1");
            assertThat(revision.status()).isEqualTo("READY");
        });
        verify(workspaceAccess, times(2)).requireResourceProject(context, PROJECT_ID);
    }

    @Test
    void addsTrimmedRevisionNoteOnlyAfterViewPermissionAndExactRevisionCheck() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 101L))
            .thenReturn(Optional.of(revision(101L, "READY")));

        service.addRevisionNote(
            PROJECT_ID,
            41L,
            101L,
            TOKEN,
            new com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos
                .AddModelRevisionNoteRequest("  复核结构节点  ")
        );

        verify(gateway).addRevisionNote(7L, PROJECT_ID, 41L, 101L, "复核结构节点");
    }

    @Test
    void rejectsBlankOrOversizedRevisionNotes() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 101L))
            .thenReturn(Optional.of(revision(101L, "READY")));

        assertThatThrownBy(() -> service.addRevisionNote(
            PROJECT_ID,
            41L,
            101L,
            TOKEN,
            new com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos
                .AddModelRevisionNoteRequest("   ")
        )).hasMessage("版本说明不能为空");

        assertThatThrownBy(() -> service.addRevisionNote(
            PROJECT_ID,
            41L,
            101L,
            TOKEN,
            new com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos
                .AddModelRevisionNoteRequest("说".repeat(1001))
        )).hasMessage("版本说明不能超过 1000 个字符");
    }

    @Test
    void retriesOnlyFailedExactRevisionWithUploadVersionPermission() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_UPLOAD_VERSION)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 102L))
            .thenReturn(Optional.of(revision(102L, "FAILED")));
        when(gateway.retryProcessing(7L, PROJECT_ID, 41L, 102L))
            .thenReturn(revision(102L, "PROCESSING"));

        var result = service.retryProcessing(PROJECT_ID, 41L, 102L, TOKEN);

        assertThat(result.revisionId()).isEqualTo(102L);
        assertThat(result.status()).isEqualTo("PROCESSING");
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_UPLOAD_VERSION);
    }

    @Test
    void downloadRequiresBimPermissionBeforeDelegatingToFileRevisionTicket() {
        Instant expiresAt = Instant.parse("2026-07-22T11:00:00Z");
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_DOWNLOAD)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 102L))
            .thenReturn(Optional.of(revision(102L, "FAILED")));
        when(assetAccess.issueRevision(PROJECT_ID, 31L, 102L, AssetAccessSession.Action.DOWNLOAD, TOKEN))
            .thenReturn(new AssetAccessService.IssuedTicket("opaque-download", expiresAt));

        var ticket = service.createDownloadTicket(PROJECT_ID, 41L, 102L, TOKEN);

        assertThat(ticket.handle()).isEqualTo("opaque-download");
        assertThat(ticket.expiresAt()).isEqualTo(expiresAt);
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_DOWNLOAD);
        verify(assetAccess).issueRevision(
            PROJECT_ID, 31L, 102L, AssetAccessSession.Action.DOWNLOAD, TOKEN
        );
    }

    @Test
    void viewerTicketIsBoundToTheRequestedReadyRevisionAndExactViewerJob() {
        Instant expiresAt = Instant.parse("2026-07-22T11:00:00Z");
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 101L))
            .thenReturn(Optional.of(revision(101L, "READY")));
        when(gateway.requireReadyViewer(PROJECT_ID, 41L, 101L)).thenReturn(
            new CollaborationModelGateway.ReadyViewerRecord(PROJECT_ID, 31L, 41L, 101L, 501L)
        );
        var bootstrap = new ViewerBootstrapResponse(
            "opaque-viewer",
            501L,
            null,
            "/api/collaboration/viewer-assets/opaque-viewer/model/root.glt",
            "/api/collaboration/viewer-assets/opaque-viewer/static/ThreeJsEngine",
            "viewer-ticket",
            expiresAt
        );
        when(collaboration.createViewerSession(PROJECT_ID, TOKEN, new ViewerSessionRequest(501L)))
            .thenReturn(new ViewerSessionGrant(
                bootstrap,
                "cookie-secret",
                "/api/collaboration/viewer-assets/opaque-viewer/",
                Duration.ofMinutes(5)
            ));

        var issued = service.createViewerTicket(PROJECT_ID, 41L, 101L, TOKEN);

        assertThat(issued.ticket().revisionId()).isEqualTo(101L);
        assertThat(issued.ticket().viewerTaskId()).isEqualTo(501L);
        assertThat(issued.ticket().handle()).isEqualTo("opaque-viewer");
        assertThat(issued.cookieValue()).isEqualTo("cookie-secret");
        assertThat(issued.cookiePath()).isEqualTo("/api/collaboration/viewer-assets/opaque-viewer/");
        verify(collaboration).createViewerSession(PROJECT_ID, TOKEN, new ViewerSessionRequest(501L));
    }

    @Test
    void movesEngineeringNodeOnlyAfterWorkspaceAndDualOwnerGuards() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_MOVE_NODE)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.moveEngineeringNode(7L, PROJECT_ID, 41L, 62L, "调整到地下室"))
            .thenReturn(new CollaborationModelGateway.ModelRecord(
                PROJECT_ID, 31L, 41L, "B2 结构模型", 62L, identity(101L), identity(102L), false
            ));

        var result = service.moveEngineeringNode(
            PROJECT_ID,
            41L,
            TOKEN,
            new com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos
                .UpdateModelEngineeringNodeRequest(62L, "调整到地下室")
        );

        assertThat(result.sectionNodeId()).isEqualTo(62L);
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_MOVE_NODE);
        verify(ownerGuard).requireOwner(context);
        verify(gateway).moveEngineeringNode(7L, PROJECT_ID, 41L, 62L, "调整到地下室");
    }

    @Test
    void archivesOnlyTheExactModelAfterWorkspaceAndDualOwnerGuards() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_ARCHIVE)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.archive(7L, PROJECT_ID, 41L)).thenReturn(new CollaborationModelGateway.ModelRecord(
            PROJECT_ID, 31L, 41L, "B2 结构模型", 61L, identity(101L), identity(102L), true
        ));

        var result = service.archive(PROJECT_ID, 41L, TOKEN);

        assertThat(result.archived()).isTrue();
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_ARCHIVE);
        verify(ownerGuard).requireOwner(context);
        verify(gateway).archive(7L, PROJECT_ID, 41L);
    }

    @Test
    void restoresOnlyTheExactModelAfterWorkspaceAndDualOwnerGuards() {
        var archived = new CollaborationModelGateway.ModelRecord(
            PROJECT_ID, 31L, 41L, "B2 结构模型", 61L, identity(101L), identity(102L), true
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_RESTORE)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(archived));
        when(gateway.restore(7L, PROJECT_ID, 41L)).thenReturn(modelRecord());

        var result = service.restore(PROJECT_ID, 41L, TOKEN);

        assertThat(result.archived()).isFalse();
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_RESTORE);
        verify(ownerGuard).requireOwner(context);
        verify(gateway).restore(7L, PROJECT_ID, 41L);
    }

    @Test
    void missingGatewayFailsWithExplicitServiceUnavailableOnlyAfterWorkspacePermission() {
        @SuppressWarnings("unchecked")
        ObjectProvider<CollaborationModelGateway> missing = mock(ObjectProvider.class);
        when(missing.getIfUnique()).thenReturn(null);
        var unavailable = new CollaborationModelService(
            workspaceAccess,
            ownerGuard,
            missing,
            collaboration,
            assetAccess
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);

        assertThatThrownBy(() -> unavailable.listModels(PROJECT_ID, TOKEN))
            .isInstanceOfSatisfying(
                com.zhuoyu.delivery.shared.exception.BusinessException.class,
                exception -> {
                    assertThat(exception.getCode()).isEqualTo("COLLAB_MODEL_GATEWAY_UNAVAILABLE");
                    assertThat(exception.getStatus().value()).isEqualTo(503);
                }
            );
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_VIEW);
    }

    @Test
    void rejectsCrossProjectModelReturnedByGateway() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModels(PROJECT_ID)).thenReturn(List.of(new CollaborationModelGateway.ModelRecord(
            999L, 31L, 41L, "越权模型", null, null, null, false
        )));
        doThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        )).when(workspaceAccess).requireResourceProject(context, 999L);

        assertThatThrownBy(() -> service.listModels(PROJECT_ID, TOKEN))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .hasMessage("目标资源不存在或已无权访问");
    }

    @Test
    void allRevisionActionsRejectRevisionBoundToAnotherModelBeforeSideEffects() {
        var wrongModelRevision = new CollaborationModelGateway.RevisionRecord(
            PROJECT_ID,
            31L,
            42L,
            102L,
            2,
            "V2",
            "other.rvt",
            2048L,
            null,
            "FAILED",
            "CONVERSION_FAILED",
            "failed",
            7L,
            "张三",
            Instant.parse("2026-07-22T10:00:00Z"),
            null
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_UPLOAD_VERSION)).thenReturn(context);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_DOWNLOAD)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 102L)).thenReturn(Optional.of(wrongModelRevision));

        assertThatThrownBy(() -> service.addRevisionNote(
            PROJECT_ID,
            41L,
            102L,
            TOKEN,
            new com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos
                .AddModelRevisionNoteRequest("说明")
        )).hasMessage("目标资源不存在或已无权访问");
        assertThatThrownBy(() -> service.retryProcessing(PROJECT_ID, 41L, 102L, TOKEN))
            .hasMessage("目标资源不存在或已无权访问");
        assertThatThrownBy(() -> service.createViewerTicket(PROJECT_ID, 41L, 102L, TOKEN))
            .hasMessage("目标资源不存在或已无权访问");
        assertThatThrownBy(() -> service.createDownloadTicket(PROJECT_ID, 41L, 102L, TOKEN))
            .hasMessage("目标资源不存在或已无权访问");

        verify(gateway, never()).addRevisionNote(7L, PROJECT_ID, 41L, 102L, "说明");
        verify(gateway, never()).retryProcessing(7L, PROJECT_ID, 41L, 102L);
        verify(gateway, never()).requireReadyViewer(PROJECT_ID, 41L, 102L);
        verify(assetAccess, never()).issueRevision(
            PROJECT_ID, 31L, 102L, AssetAccessSession.Action.DOWNLOAD, TOKEN
        );
    }

    @Test
    void viewerRejectsFailedRevisionWithoutIssuingAnyViewerSession() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 102L))
            .thenReturn(Optional.of(revision(102L, "FAILED")));

        assertThatThrownBy(() -> service.createViewerTicket(PROJECT_ID, 41L, 102L, TOKEN))
            .isInstanceOfSatisfying(
                com.zhuoyu.delivery.shared.exception.BusinessException.class,
                exception -> {
                    assertThat(exception.getCode()).isEqualTo("COLLAB_MODEL_REVISION_NOT_READY");
                    assertThat(exception.getStatus().value()).isEqualTo(409);
                }
            );
        verify(gateway, never()).requireReadyViewer(PROJECT_ID, 41L, 102L);
        verify(collaboration, never()).createViewerSession(
            eq(PROJECT_ID),
            eq(TOKEN),
            any(ViewerSessionRequest.class)
        );
    }

    @Test
    void retryRejectsReadyRevisionWithoutReprocessingSideEffect() {
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_UPLOAD_VERSION)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 101L))
            .thenReturn(Optional.of(revision(101L, "READY")));

        assertThatThrownBy(() -> service.retryProcessing(PROJECT_ID, 41L, 101L, TOKEN))
            .isInstanceOfSatisfying(
                com.zhuoyu.delivery.shared.exception.BusinessException.class,
                exception -> {
                    assertThat(exception.getCode()).isEqualTo("COLLAB_MODEL_REVISION_NOT_FAILED");
                    assertThat(exception.getStatus().value()).isEqualTo(409);
                }
            );
        verify(gateway, never()).retryProcessing(7L, PROJECT_ID, 41L, 101L);
    }

    @Test
    void viewerRejectsCookiePathThatIsBroaderThanTheIssuedOpaqueHandle() {
        Instant expiresAt = Instant.parse("2026-07-22T11:00:00Z");
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(gateway.findModel(PROJECT_ID, 41L)).thenReturn(Optional.of(modelRecord()));
        when(gateway.findRevision(PROJECT_ID, 41L, 101L))
            .thenReturn(Optional.of(revision(101L, "READY")));
        when(gateway.requireReadyViewer(PROJECT_ID, 41L, 101L)).thenReturn(
            new CollaborationModelGateway.ReadyViewerRecord(PROJECT_ID, 31L, 41L, 101L, 501L)
        );
        when(collaboration.createViewerSession(PROJECT_ID, TOKEN, new ViewerSessionRequest(501L)))
            .thenReturn(new ViewerSessionGrant(
                new ViewerBootstrapResponse(
                    "opaque-viewer",
                    501L,
                    null,
                    "/api/collaboration/viewer-assets/opaque-viewer/model/root.glt",
                    "/api/collaboration/viewer-assets/opaque-viewer/static/ThreeJsEngine",
                    "viewer-ticket",
                    expiresAt
                ),
                "cookie-secret",
                "/",
                Duration.ofMinutes(5)
            ));

        assertThatThrownBy(() -> service.createViewerTicket(PROJECT_ID, 41L, 101L, TOKEN))
            .hasMessage("目标资源不存在或已无权访问");
    }

    @Test
    void everyFacadeEntryChecksItsExactPermissionBeforeMissingGatewayReturns503() {
        @SuppressWarnings("unchecked")
        ObjectProvider<CollaborationModelGateway> missing = mock(ObjectProvider.class);
        when(missing.getIfUnique()).thenReturn(null);
        var unavailable = new CollaborationModelService(
            workspaceAccess,
            ownerGuard,
            missing,
            collaboration,
            assetAccess
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_VIEW)).thenReturn(context);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_UPLOAD_VERSION)).thenReturn(context);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_DOWNLOAD)).thenReturn(context);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_MOVE_NODE)).thenReturn(context);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_ARCHIVE)).thenReturn(context);
        when(workspaceAccess.requireAccess(PROJECT_ID, TOKEN, BIM_RESTORE)).thenReturn(context);

        assertGatewayUnavailable(() -> unavailable.listModels(PROJECT_ID, TOKEN));
        assertGatewayUnavailable(() -> unavailable.getModel(PROJECT_ID, 41L, TOKEN));
        assertGatewayUnavailable(() -> unavailable.listVersions(PROJECT_ID, 41L, TOKEN));
        assertGatewayUnavailable(() -> unavailable.addRevisionNote(
            PROJECT_ID,
            41L,
            101L,
            TOKEN,
            new com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos
                .AddModelRevisionNoteRequest("复核说明")
        ));
        assertGatewayUnavailable(() -> unavailable.retryProcessing(PROJECT_ID, 41L, 101L, TOKEN));
        assertGatewayUnavailable(() -> unavailable.createViewerTicket(PROJECT_ID, 41L, 101L, TOKEN));
        assertGatewayUnavailable(() -> unavailable.createDownloadTicket(PROJECT_ID, 41L, 101L, TOKEN));
        assertGatewayUnavailable(() -> unavailable.moveEngineeringNode(
            PROJECT_ID,
            41L,
            TOKEN,
            new com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos
                .UpdateModelEngineeringNodeRequest(61L, "调整节点")
        ));
        assertGatewayUnavailable(() -> unavailable.archive(PROJECT_ID, 41L, TOKEN));
        assertGatewayUnavailable(() -> unavailable.restore(PROJECT_ID, 41L, TOKEN));

        verify(workspaceAccess, times(5)).requireAccess(PROJECT_ID, TOKEN, BIM_VIEW);
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_UPLOAD_VERSION);
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_DOWNLOAD);
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_MOVE_NODE);
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_ARCHIVE);
        verify(workspaceAccess).requireAccess(PROJECT_ID, TOKEN, BIM_RESTORE);
        verify(ownerGuard, times(3)).requireOwner(context);
        verify(missing, times(10)).getIfUnique();
        verifyNoInteractions(collaboration, assetAccess);
    }

    private static void assertGatewayUnavailable(
        org.assertj.core.api.ThrowableAssert.ThrowingCallable action
    ) {
        assertThatThrownBy(action)
            .isInstanceOfSatisfying(
                com.zhuoyu.delivery.shared.exception.BusinessException.class,
                exception -> {
                    assertThat(exception.getCode()).isEqualTo("COLLAB_MODEL_GATEWAY_UNAVAILABLE");
                    assertThat(exception.getStatus().value()).isEqualTo(503);
                }
            );
    }

    private static CollaborationModelGateway.ModelRecord modelRecord() {
        return new CollaborationModelGateway.ModelRecord(
            PROJECT_ID, 31L, 41L, "B2 结构模型", 61L, identity(101L), identity(102L), false
        );
    }

    private static CollaborationModelGateway.RevisionRecord revision(Long revisionId, String status) {
        return new CollaborationModelGateway.RevisionRecord(
            PROJECT_ID,
            31L,
            41L,
            revisionId,
            revisionId.equals(101L) ? 1 : 2,
            revisionId.equals(101L) ? "V1" : "V2",
            "structure.rvt",
            1024L,
            "版本说明",
            status,
            null,
            null,
            7L,
            "张三",
            Instant.parse("2026-07-22T10:00:00Z"),
            "READY".equals(status) ? Instant.parse("2026-07-22T10:05:00Z") : null
        );
    }

    private static CollaborationModelGateway.RevisionIdentity identity(Long revisionId) {
        return new CollaborationModelGateway.RevisionIdentity(PROJECT_ID, 31L, 41L, revisionId);
    }
}
