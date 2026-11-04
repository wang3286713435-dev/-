package com.zhuoyu.delivery.collaboration.assetaccess.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.collaboration.assetaccess.repository.JdbcAssetAccessSessionRepository;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;

class AssetAccessServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-22T01:00:00Z");
    private static final Long PROJECT_ID = 503L;
    private static final String WORKSPACE_TOKEN = "workspace-token";
    private static final ProjectPermission FILE_PREVIEW =
        new ProjectPermission("FILE", "PREVIEW", DataScope.PROJECT);
    private static final ProjectPermission FILE_DOWNLOAD =
        new ProjectPermission("FILE", "DOWNLOAD", DataScope.PROJECT);
    private static final ProjectPermission BIM_DOWNLOAD =
        new ProjectPermission("BIM", "DOWNLOAD", DataScope.PROJECT);

    private WorkspaceAccessService workspaceAccess;
    private JdbcAssetAccessSessionRepository sessions;
    private AssetContentGateway contentGateway;
    private ProjectAuditService audit;
    private CollaborationTokenCodec tokenCodec;
    private AssetAccessService service;
    private WorkspaceAccessContext context;

    @Test
    void contentOpenKeepsAuditTransactionalButCommitsSecurityRevocationOnBusinessDenial()
        throws NoSuchMethodException {
        Transactional transactional = AssetAccessService.class
            .getMethod("open", String.class)
            .getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
        assertThat(transactional.noRollbackFor()).contains(BusinessException.class);
    }

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        sessions = mock(JdbcAssetAccessSessionRepository.class);
        contentGateway = mock(AssetContentGateway.class);
        audit = mock(ProjectAuditService.class);
        tokenCodec = new CollaborationTokenCodec();
        service = new AssetAccessService(
            workspaceAccess,
            sessions,
            contentGateway,
            tokenCodec,
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit
        );
        context = new WorkspaceAccessContext(
            101L, 7L, PROJECT_ID, 81L, ProjectMembership.MemberType.INTERNAL,
            4L, NOW.plusSeconds(1800)
        );
        when(sessions.lockActiveFileState(PROJECT_ID, 88L)).thenReturn(Optional.of(
            new JdbcAssetAccessSessionRepository.ActiveFileState(12L, 0L, 0L)
        ));
    }

    @Test
    void currentPreviewTicketStoresOnlyDigestAndFixedRevisionChecksum() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_PREVIEW))
            .thenReturn(context);
        when(contentGateway.resolveCurrent(PROJECT_ID, 88L)).thenReturn(target);
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "report.pdf", "application/pdf", 1L,
            new ByteArrayResource(new byte[] {1})
        ));
        when(sessions.lockActiveFileState(PROJECT_ID, 88L)).thenReturn(Optional.of(
            new JdbcAssetAccessSessionRepository.ActiveFileState(12L, 7L, 9L)
        ));
        when(sessions.insert(any())).thenReturn(301L);

        AssetAccessService.IssuedTicket issued = service.issueCurrent(
            PROJECT_ID, 88L, AssetAccessSession.Action.PREVIEW, WORKSPACE_TOKEN
        );

        var captured = ArgumentCaptor.forClass(AssetAccessSession.New.class);
        verify(sessions).insert(captured.capture());
        assertThat(tokenCodec.matchesHash(issued.handle(), captured.getValue().handleDigest().value())).isTrue();
        assertThat(captured.getValue().target()).isEqualTo(target);
        assertThat(captured.getValue().selectionMode())
            .isEqualTo(AssetAccessSession.SelectionMode.CURRENT);
        assertThat(captured.getValue().currentRevisionEpoch()).isEqualTo(7L);
        assertThat(captured.getValue().lifecycleEpoch()).isEqualTo(9L);
        assertThat(captured.getValue().expiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(issued.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(captured.getValue().handleDigest()).isNotEqualTo(new TokenDigest(issued.handle()));

        var order = inOrder(workspaceAccess, contentGateway, sessions);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_PREVIEW);
        order.verify(contentGateway).resolveCurrent(PROJECT_ID, 88L);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
        order.verify(contentGateway).open(target);
        order.verify(sessions).lockActiveFileState(PROJECT_ID, 88L);
        order.verify(sessions).insert(any());
    }

    @Test
    void unreadableFixedObjectStopsTicketBeforePersistence() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_PREVIEW))
            .thenReturn(context);
        when(contentGateway.resolveCurrent(PROJECT_ID, 88L)).thenReturn(target);
        doThrow(new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        )).when(contentGateway).open(target);

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID, 88L, AssetAccessSession.Action.PREVIEW, WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");

        verify(sessions, never()).insert(any());
        verifyNoInteractions(audit);
    }

    @Test
    void expectedCurrentRevisionIsRecheckedBeforeTicketPersistence() {
        var changedTarget = new AssetAccessSession.RevisionTarget(
            PROJECT_ID, 88L, 13L, "changed"
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_PREVIEW))
            .thenReturn(context);
        when(contentGateway.resolveCurrent(PROJECT_ID, 88L)).thenReturn(changedTarget);

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID,
            88L,
            12L,
            AssetAccessSession.Action.PREVIEW,
            WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");

        verify(sessions, never()).lockActiveFileState(PROJECT_ID, 88L);
        verify(sessions, never()).insert(any());
        verifyNoInteractions(audit);
    }

    @Test
    void explicitRevisionFromAnotherProjectIsHiddenBeforeTicketPersistence() {
        var target = new AssetAccessSession.RevisionTarget(999L, 88L, 12L, "abc");
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_DOWNLOAD))
            .thenReturn(context);
        when(contentGateway.resolveRevision(PROJECT_ID, 88L, 12L)).thenReturn(target);
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "report.pdf", "application/pdf", 1L,
            new ByteArrayResource(new byte[] {1})
        ));
        when(workspaceAccess.requireResourceProject(context, 999L)).thenThrow(new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND", "目标资源不存在或已无权访问", HttpStatus.NOT_FOUND
        ));

        assertThatThrownBy(() -> service.issueRevision(
            PROJECT_ID, 88L, 12L, AssetAccessSession.Action.DOWNLOAD, WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");

        verify(sessions, never()).insert(any());
        verifyNoInteractions(audit);
    }

    @Test
    void fixedRevisionTicketFreezesLifecycleButNotCurrentRevisionEpoch() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_PREVIEW))
            .thenReturn(context);
        when(contentGateway.resolveRevision(PROJECT_ID, 88L, 12L)).thenReturn(target);
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "report.pdf", "application/pdf", 1L,
            new ByteArrayResource(new byte[] {1})
        ));
        when(sessions.lockActiveFileState(PROJECT_ID, 88L)).thenReturn(Optional.of(
            new JdbcAssetAccessSessionRepository.ActiveFileState(35L, 8L, 9L)
        ));
        when(sessions.insert(any())).thenReturn(301L);

        service.issueRevision(
            PROJECT_ID, 88L, 12L, AssetAccessSession.Action.PREVIEW, WORKSPACE_TOKEN
        );

        var captured = ArgumentCaptor.forClass(AssetAccessSession.New.class);
        verify(sessions).insert(captured.capture());
        assertThat(captured.getValue().selectionMode())
            .isEqualTo(AssetAccessSession.SelectionMode.FIXED_REVISION);
        assertThat(captured.getValue().currentRevisionEpoch()).isNull();
        assertThat(captured.getValue().lifecycleEpoch()).isEqualTo(9L);
    }

    @Test
    void unsupportedPreviewIsRejectedBeforeTicketPersistenceInsteadOfDownloading() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_PREVIEW))
            .thenReturn(context);
        when(contentGateway.resolveCurrent(PROJECT_ID, 88L)).thenReturn(target);
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "archive.zip", "application/octet-stream", 1L,
            new ByteArrayResource(new byte[] {1})
        ));

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID, 88L, AssetAccessSession.Action.PREVIEW, WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_PREVIEW_UNSUPPORTED");

        verify(sessions, never()).insert(any());
        verifyNoInteractions(audit);
    }

    @Test
    void modelDownloadTicketRequiresFileAndBimPermissionBeforePersistence() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_DOWNLOAD))
            .thenReturn(context);
        when(contentGateway.resolveCurrent(PROJECT_ID, 88L)).thenReturn(target);
        when(contentGateway.isModelAsset(target)).thenReturn(true);
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, BIM_DOWNLOAD
        )).thenReturn(context);
        when(sessions.insert(any())).thenReturn(301L);

        service.issueCurrent(PROJECT_ID, 88L, AssetAccessSession.Action.DOWNLOAD, WORKSPACE_TOKEN);

        var order = inOrder(workspaceAccess, contentGateway, sessions);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_DOWNLOAD);
        order.verify(contentGateway).resolveCurrent(PROJECT_ID, 88L);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
        order.verify(contentGateway).isModelAsset(target);
        order.verify(workspaceAccess).requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, BIM_DOWNLOAD
        );
        order.verify(sessions).insert(any());
    }

    @Test
    void missingBimDownloadPermissionStopsModelTicketBeforePersistence() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_DOWNLOAD))
            .thenReturn(context);
        when(contentGateway.resolveCurrent(PROJECT_ID, 88L)).thenReturn(target);
        when(contentGateway.isModelAsset(target)).thenReturn(true);
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, BIM_DOWNLOAD
        )).thenThrow(new BusinessException(
            "COLLAB_ACTION_FORBIDDEN", "当前项目角色无权执行此操作", HttpStatus.FORBIDDEN
        ));

        assertThatThrownBy(() -> service.issueCurrent(
            PROJECT_ID, 88L, AssetAccessSession.Action.DOWNLOAD, WORKSPACE_TOKEN
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_ACTION_FORBIDDEN");

        verify(sessions, never()).insert(any());
        verifyNoInteractions(audit);
    }

    @Test
    void everyContentOpenRevalidatesWorkspacePrincipalPermissionAndFixedTarget() {
        String handle = "opaque-handle";
        var target = new AssetAccessSession.LegacyTarget(PROJECT_ID, 88L, 22L, "abc");
        var stored = storedSession(AssetAccessSession.Action.DOWNLOAD, target);
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(stored));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_DOWNLOAD
        )).thenReturn(context);
        var resource = new ByteArrayResource("abcdef".getBytes(StandardCharsets.UTF_8));
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "model.ifc", "application/octet-stream", 6L, resource
        ));

        AssetAccessService.AuthorizedContent content = service.open(handle);

        assertThat(content.resource()).isSameAs(resource);
        assertThat(content.fileName()).isEqualTo("model.ifc");
        assertThat(content.dispositionType()).isEqualTo("attachment");
        var order = inOrder(sessions, workspaceAccess, contentGateway);
        order.verify(sessions).findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW));
        order.verify(workspaceAccess).requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_DOWNLOAD
        );
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
        order.verify(contentGateway).open(target);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
    }

    @Test
    void modelDownloadRechecksFileAndBimPermissionBeforeOpeningObjectContent() {
        String handle = "opaque-model-handle";
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(storedSession(AssetAccessSession.Action.DOWNLOAD, target)));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_DOWNLOAD
        )).thenReturn(context);
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, BIM_DOWNLOAD
        )).thenReturn(context);
        when(contentGateway.isModelAsset(target)).thenReturn(true);
        var resource = new ByteArrayResource(new byte[] {1});
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "model.ifc", "application/octet-stream", 1L, resource
        ));

        assertThat(service.open(handle).resource()).isSameAs(resource);

        var order = inOrder(sessions, workspaceAccess, contentGateway);
        order.verify(sessions).findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW));
        order.verify(workspaceAccess).requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_DOWNLOAD
        );
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
        order.verify(contentGateway).isModelAsset(target);
        order.verify(workspaceAccess).requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, BIM_DOWNLOAD
        );
        order.verify(contentGateway).open(target);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
    }

    @Test
    void revokedBimDownloadPermissionStopsModelBeforeObjectContentIsOpened() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(storedSession(AssetAccessSession.Action.DOWNLOAD, target)));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_DOWNLOAD
        )).thenReturn(context);
        when(contentGateway.isModelAsset(target)).thenReturn(true);
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, BIM_DOWNLOAD
        )).thenThrow(new BusinessException(
            "COLLAB_ACTION_FORBIDDEN", "当前项目角色无权执行此操作", HttpStatus.FORBIDDEN
        ));

        assertThatThrownBy(() -> service.open("opaque-model-handle"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_ACTION_FORBIDDEN");

        verify(contentGateway, never()).open(target);
        verifyNoInteractions(audit);
    }

    @Test
    void removedMemberStopsContentBeforeSharedStorageIsOpened() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(storedSession(AssetAccessSession.Action.PREVIEW, target)));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW
        )).thenThrow(new BusinessException(
            "COLLAB_SESSION_STALE", "项目成员或权限已变化", HttpStatus.UNAUTHORIZED
        ));

        assertThatThrownBy(() -> service.open("opaque-handle"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");

        verifyNoInteractions(contentGateway);
    }

    @Test
    void currentTicketIsRevokedBeforeContentOpenAfterCurrentEpochChanges() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        var stored = new AssetAccessSession(
            301L, 101L, 7L, PROJECT_ID, 81L, 4L,
            AssetAccessSession.Action.PREVIEW,
            AssetAccessSession.SelectionMode.CURRENT,
            7L,
            9L,
            target,
            NOW.plusSeconds(300)
        );
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(stored));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW
        )).thenReturn(context);
        when(sessions.lockActiveFileState(PROJECT_ID, 88L)).thenReturn(Optional.of(
            new JdbcAssetAccessSessionRepository.ActiveFileState(12L, 8L, 9L)
        ));

        assertThatThrownBy(() -> service.open("stale-current-handle"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_ASSET_ACCESS_INVALID");

        verify(sessions).revokeById(301L, NOW);
        verify(contentGateway, never()).open(target);
        verifyNoInteractions(audit);
    }

    @Test
    void fixedTicketSurvivesCurrentSwitchButFailsAfterLifecycleChange() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        var stored = new AssetAccessSession(
            301L, 101L, 7L, PROJECT_ID, 81L, 4L,
            AssetAccessSession.Action.PREVIEW,
            AssetAccessSession.SelectionMode.FIXED_REVISION,
            null,
            9L,
            target,
            NOW.plusSeconds(300)
        );
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(stored));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW
        )).thenReturn(context);
        when(sessions.lockActiveFileState(PROJECT_ID, 88L))
            .thenReturn(Optional.of(
                new JdbcAssetAccessSessionRepository.ActiveFileState(35L, 8L, 9L)
            ))
            .thenReturn(Optional.of(
                new JdbcAssetAccessSessionRepository.ActiveFileState(35L, 8L, 10L)
            ));
        var resource = new ByteArrayResource(new byte[] {1});
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "report.pdf", "application/pdf", 1L, resource
        ));

        assertThat(service.open("fixed-handle").resource()).isSameAs(resource);
        assertThatThrownBy(() -> service.open("fixed-handle"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_ASSET_ACCESS_INVALID");

        verify(contentGateway).open(target);
        verify(sessions).revokeById(301L, NOW);
    }

    @Test
    void brokenFixedContentRevokesTheTicketBeforeReturningTheFailure() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(storedSession(AssetAccessSession.Action.PREVIEW, target)));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW
        )).thenReturn(context);
        when(contentGateway.open(target)).thenThrow(new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        ));

        assertThatThrownBy(() -> service.open("opaque-handle"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");

        verify(sessions).revokeById(301L, NOW);
        verifyNoInteractions(audit);
    }

    @Test
    void targetMismatchFailsClosedEvenAfterSharedGatewayReturnsContent() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(storedSession(AssetAccessSession.Action.PREVIEW, target)));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW
        )).thenReturn(context);
        CloseAwareInputStream input = new CloseAwareInputStream(new byte[] {1});
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 99L, "other.pdf", "application/pdf", 1L, new InputStreamResource(input)
        ));

        assertThatThrownBy(() -> service.open("opaque-handle"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");

        verify(audit, never()).record(
            any(), any(), any(ProjectAuditService.Action.class), any(ProjectAuditService.Target.class), any()
        );
        verify(sessions).revokeById(301L, NOW);
        assertThat(input.closed).isTrue();
    }

    @Test
    void activeContentPreviewIsForcedToSafeDownload() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(storedSession(AssetAccessSession.Action.PREVIEW, target)));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW
        )).thenReturn(context);
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID,
            88L,
            "report.html",
            "text/html;charset=UTF-8",
            18L,
            new ByteArrayResource("<script></script>".getBytes(StandardCharsets.UTF_8))
        ));

        AssetAccessService.AuthorizedContent opened = service.open("opaque-handle");

        assertThat(opened.dispositionType()).isEqualTo("attachment");
        assertThat(opened.contentType()).isEqualTo("application/octet-stream");
    }

    @Test
    void pdfPreviewRemainsInline() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(storedSession(AssetAccessSession.Action.PREVIEW, target)));
        when(workspaceAccess.requireSessionAccess(
            101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW
        )).thenReturn(context);
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "report.pdf", "application/pdf", 1L,
            new ByteArrayResource(new byte[] {1})
        ));

        AssetAccessService.AuthorizedContent opened = service.open("opaque-handle");

        assertThat(opened.dispositionType()).isEqualTo("inline");
        assertThat(opened.contentType()).isEqualTo("application/pdf");
    }

    @Test void officePreviewTicketFreezesArtifactAfterWorkspaceAuthorization() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_PREVIEW)).thenReturn(context);
        when(contentGateway.resolveCurrent(PROJECT_ID, 88L)).thenReturn(target);
        when(contentGateway.prepareOfficePreview(target, 7L)).thenReturn(Optional.of(901L));
        when(sessions.insert(any())).thenReturn(301L);
        service.issueCurrent(PROJECT_ID, 88L, AssetAccessSession.Action.PREVIEW, WORKSPACE_TOKEN);
        verify(sessions).bindOfficeArtifact(301L, 901L);
        verify(contentGateway, never()).open(target);
    }

    @Test void officeOpenRechecksAuthorizationThenReadsOnlyFrozenArtifact() {
        var target = new AssetAccessSession.RevisionTarget(PROJECT_ID, 88L, 12L, "abc");
        when(sessions.findActive(any(TokenDigest.class), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(storedSession(AssetAccessSession.Action.PREVIEW, target)));
        when(workspaceAccess.requireSessionAccess(101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW)).thenReturn(context);
        when(sessions.findOfficeArtifact(301L)).thenReturn(Optional.of(901L));
        when(contentGateway.openPreview(target, 901L)).thenReturn(new AssetContentGateway.OpenedContent(
            PROJECT_ID, 88L, "preview.pdf", "application/pdf", 4L, new ByteArrayResource(new byte[]{1,2,3,4})));
        var opened=service.open("office-handle");
        assertThat(opened.dispositionType()).isEqualTo("inline");
        verify(contentGateway,never()).open(target);
        var order=inOrder(workspaceAccess,contentGateway);
        order.verify(workspaceAccess).requireSessionAccess(101L, 7L, PROJECT_ID, 81L, 4L, FILE_PREVIEW);
        order.verify(contentGateway).openPreview(target,901L);
    }

    private AssetAccessSession storedSession(
        AssetAccessSession.Action action,
        AssetAccessSession.Target target
    ) {
        AssetAccessSession.SelectionMode selectionMode =
            target instanceof AssetAccessSession.RevisionTarget
                ? AssetAccessSession.SelectionMode.FIXED_REVISION
                : AssetAccessSession.SelectionMode.LEGACY_EXACT;
        return new AssetAccessSession(
            301L, 101L, 7L, PROJECT_ID, 81L, 4L,
            action, selectionMode, null, 0L, target, NOW.plusSeconds(300)
        );
    }

    private static final class CloseAwareInputStream extends ByteArrayInputStream {
        private boolean closed;

        private CloseAwareInputStream(byte[] buffer) {
            super(buffer);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }
}
