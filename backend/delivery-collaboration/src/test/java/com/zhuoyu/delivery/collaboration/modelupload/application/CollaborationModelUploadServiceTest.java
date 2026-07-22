package com.zhuoyu.delivery.collaboration.modelupload.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.modelupload.domain.ModelUploadSession;
import com.zhuoyu.delivery.collaboration.modelupload.repository.JdbcModelUploadSessionRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.datasteward.stagedupload.StagedUploadApplicationService;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationProtocol;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;

class CollaborationModelUploadServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-22T00:00:00Z");
    private static final String CHECKSUM = "a".repeat(64);

    private WorkspaceAccessService workspaceAccess;
    private JdbcModelUploadSessionRepository repository;
    private ModelUploadTargetGateway targets;
    private ModelUploadFinalizationGateway finalization;
    private StagedUploadApplicationService stagedUploads;
    private CollaborationTokenCodec tokenCodec;
    private CollaborationModelUploadService service;

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        repository = mock(JdbcModelUploadSessionRepository.class);
        targets = mock(ModelUploadTargetGateway.class);
        finalization = mock(ModelUploadFinalizationGateway.class);
        stagedUploads = mock(StagedUploadApplicationService.class);
        tokenCodec = mock(CollaborationTokenCodec.class);
        service = new CollaborationModelUploadService(
            workspaceAccess,
            repository,
            provider(targets),
            provider(finalization),
            stagedUploads,
            tokenCodec,
            new ModelUploadRequestDigest(),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void prepareNewModelChecksCreatePermissionAndStoresOnlyTicketHash() {
        WorkspaceAccessContext context = context();
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context);
        when(repository.findByIdempotency(503L, 91L, "new-model-1")).thenReturn(Optional.empty());
        when(tokenCodec.randomToken()).thenReturn("raw-ticket");
        when(tokenCodec.sha256("raw-ticket")).thenReturn("stored-ticket-hash");

        CollaborationBimDtos.PreparedModelUpload prepared = service.prepareNewModel(
            503L,
            "workspace-token",
            new CollaborationBimDtos.PrepareModelUploadRequest(
                "new-model-1", "B2 结构模型", 51L, "首次上传", "model.rvt",
                "application/x-rvt", 1024L, "sha256:" + CHECKSUM
            )
        );

        assertThat(prepared.uploadTicket()).isEqualTo("raw-ticket");
        assertThat(prepared.uploadUrl()).contains("/projects/503/model-uploads/").endsWith("/content");
        verify(targets).requireNewModelTarget(503L, 51L);
        var captor = ArgumentCaptor.forClass(ModelUploadSession.class);
        verify(repository).insert(captor.capture());
        assertThat(captor.getValue().uploadTicketHash()).isEqualTo("stored-ticket-hash");
        assertThat(captor.getValue().clientChecksum()).isEqualTo(CHECKSUM);
        assertThat(captor.getValue().requiredPermission().actionCode()).isEqualTo("CREATE");
    }

    @Test
    void sameIdempotencyKeyWithDifferentRequestDigestReturnsConflict() {
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(repository.findByIdempotency(503L, 91L, "new-model-1"))
            .thenReturn(Optional.of(existingSession("different-digest")));
        when(tokenCodec.randomToken()).thenReturn("raw-ticket");
        when(tokenCodec.sha256("raw-ticket")).thenReturn("stored-ticket-hash");

        assertThatThrownBy(() -> service.prepareNewModel(503L, "workspace-token", request()))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("COLLAB_UPLOAD_IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void sameRequestRetryReusesSessionAndRotatesOneTimeTicket() {
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        ModelUploadSession existing = existingSession(requestDigest());
        when(repository.findByIdempotency(503L, 91L, "new-model-1"))
            .thenReturn(Optional.of(existing));
        when(tokenCodec.randomToken()).thenReturn("replacement-ticket");
        when(tokenCodec.sha256("replacement-ticket")).thenReturn("replacement-hash");
        when(repository.rotatePreparedTicket(
            existing, "replacement-hash", NOW.plusSeconds(900), NOW
        )).thenReturn(true);

        CollaborationBimDtos.PreparedModelUpload prepared = service.prepareNewModel(
            503L,
            "workspace-token",
            request()
        );

        assertThat(prepared.uploadSessionId()).isEqualTo("existing-session");
        assertThat(prepared.uploadTicket()).isEqualTo("replacement-ticket");
        verify(repository, never()).insert(any());
    }

    @Test
    void prepareRejectsDeclaredContentLargerThanTwoGibibytes() {
        CollaborationBimDtos.PrepareModelUploadRequest oversized =
            new CollaborationBimDtos.PrepareModelUploadRequest(
                "new-model-1", "B2 结构模型", 51L, null, "model.rvt",
                "application/x-rvt", CollaborationProtocol.MAX_MODEL_UPLOAD_BYTES + 1, CHECKSUM
            );

        assertThatThrownBy(() -> service.prepareNewModel(503L, "workspace-token", oversized))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("COLLAB_UPLOAD_DECLARATION_INVALID"));

        verify(workspaceAccess, never()).requireAccess(any(), any(), any());
    }

    @Test
    void missingMainOwnedGatewayFailsExplicitlyWithoutFakingPrepare() {
        CollaborationModelUploadService unavailable = new CollaborationModelUploadService(
            workspaceAccess,
            repository,
            provider((ModelUploadTargetGateway) null),
            provider((ModelUploadFinalizationGateway) null),
            stagedUploads,
            tokenCodec,
            new ModelUploadRequestDigest(),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());

        assertThatThrownBy(() -> unavailable.prepareNewModel(
            503L,
            "workspace-token",
            request()
        )).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertThat(error.getCode()).isEqualTo("COLLAB_UPLOAD_GATEWAY_UNAVAILABLE");
            assertThat(error.getStatus()).isEqualTo(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        });

        verify(repository, never()).insert(any());
    }

    private static <T> ObjectProvider<T> provider(T value) {
        @SuppressWarnings("unchecked")
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void prepareVersionRequiresUploadVersionAndInheritsAuthoritativeModelFields() {
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(targets.requireVersionTarget(503L, 301L)).thenReturn(
            new ModelUploadTargetGateway.ExistingModelTarget(
                503L, 301L, 701L, "B2 结构模型", 51L
            )
        );
        when(repository.findByIdempotency(503L, 91L, "model-301-v2"))
            .thenReturn(Optional.empty());
        when(tokenCodec.randomToken()).thenReturn("raw-ticket");
        when(tokenCodec.sha256("raw-ticket")).thenReturn("stored-ticket-hash");

        service.prepareVersion(
            503L,
            301L,
            "workspace-token",
            new CollaborationBimDtos.PrepareModelUploadRequest(
                "model-301-v2", null, null, "结构调整", "model-v2.rvt",
                "application/x-rvt", 2048L, null
            )
        );

        var permission = ArgumentCaptor.forClass(
            com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission.class
        );
        verify(workspaceAccess).requireAccess(
            org.mockito.ArgumentMatchers.eq(503L),
            org.mockito.ArgumentMatchers.eq("workspace-token"),
            permission.capture()
        );
        assertThat(permission.getValue().actionCode()).isEqualTo("UPLOAD_VERSION");
        var session = ArgumentCaptor.forClass(ModelUploadSession.class);
        verify(repository).insert(session.capture());
        assertThat(session.getValue().modelId()).isEqualTo(301L);
        assertThat(session.getValue().modelName()).isEqualTo("B2 结构模型");
        assertThat(session.getValue().sectionNodeId()).isEqualTo(51L);
        assertThat(session.getValue().requestDigest()).isEqualTo(versionRequestDigest(701L));
    }

    @Test
    void prepareVersionRejectsClientSuppliedInheritedModelFields() {
        assertThatThrownBy(() -> service.prepareVersion(
            503L,
            301L,
            "workspace-token",
            request()
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("COLLAB_UPLOAD_DECLARATION_INVALID"));

        verify(workspaceAccess, never()).requireAccess(any(), any(), any());
    }

    @Test
    void prepareVersionRejectsAnInvalidAuthoritativeFileIdentity() {
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(targets.requireVersionTarget(503L, 301L)).thenReturn(
            new ModelUploadTargetGateway.ExistingModelTarget(
                503L, 301L, 0L, "B2 结构模型", 51L
            )
        );

        assertThatThrownBy(() -> service.prepareVersion(
            503L,
            301L,
            "workspace-token",
            new CollaborationBimDtos.PrepareModelUploadRequest(
                "model-301-v2", null, null, "结构调整", "model-v2.rvt",
                "application/x-rvt", 2048L, null
            )
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("COLLAB_UPLOAD_TARGET_INVALID"));

        verify(repository, never()).insert(any());
    }

    @Test
    void retryCannotRotateTicketOwnedByAnOlderWorkspaceContext() {
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        ModelUploadSession staleContext = existingSessionWithContext(
            requestDigest(), 91L, 9L, 3L, 799L
        );
        when(repository.findByIdempotency(503L, 91L, "new-model-1"))
            .thenReturn(Optional.of(staleContext));
        when(tokenCodec.randomToken()).thenReturn("replacement-ticket");

        assertThatThrownBy(() -> service.prepareNewModel(503L, "workspace-token", request()))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("COLLAB_UPLOAD_IDEMPOTENCY_CONTEXT_MISMATCH"));

        verify(repository, never()).rotatePreparedTicket(any(), any(), any(), any());
    }

    @Test
    void concurrentPrepareUniqueKeyRaceDoesNotInvalidateWinnersTicket() {
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        ModelUploadSession winner = existingSession(requestDigest());
        when(repository.findByIdempotency(503L, 91L, "new-model-1"))
            .thenReturn(Optional.empty(), Optional.of(winner));
        when(tokenCodec.randomToken()).thenReturn("replacement-ticket");
        when(tokenCodec.sha256("replacement-ticket")).thenReturn("replacement-hash");
        doThrow(new DuplicateKeyException("concurrent winner"))
            .when(repository).insert(any());
        assertThatThrownBy(() -> service.prepareNewModel(
            503L, "workspace-token", request()
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("COLLAB_UPLOAD_PREPARE_RACE"));

        verify(repository, never()).rotatePreparedTicket(any(), any(), any(), any());
    }

    @Test
    void statusIsVisibleOnlyAfterCurrentWorkspaceContextIsRevalidated() {
        ModelUploadSession session = existingSession(requestDigest());
        when(repository.findByProjectAndId(503L, "existing-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());

        CollaborationBimDtos.ModelUpload status = service.getStatus(
            503L,
            "existing-session",
            "workspace-token"
        );

        assertThat(status.uploadSessionId()).isEqualTo("existing-session");
        assertThat(status.status()).isEqualTo("PREPARED");
        assertThat(status.revisionId()).isNull();
    }

    @Test
    void finalizedStatusFailsClosedWhenImmutableRevisionIdentityIsMissing() {
        ModelUploadSession session = versionSession(ModelUploadSession.Status.FINALIZED);
        when(repository.findByProjectAndId(503L, "version-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(finalization.findFinalized(session)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getStatus(
            503L,
            "version-session",
            "workspace-token"
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode())
                .isEqualTo("COLLAB_UPLOAD_FINALIZED_RESULT_MISSING"));
    }

    @Test
    void finalizedStatusStillRequiresCurrentUploadVersionPermission() {
        ModelUploadSession session = versionSession(ModelUploadSession.Status.FINALIZED);
        when(repository.findByProjectAndId(503L, "version-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(finalization.findFinalized(session)).thenReturn(Optional.of(
            finalizedUpload(session, 701L, 301L, 1002L, 2)
        ));

        CollaborationBimDtos.ModelUpload status = service.getStatus(
            503L,
            "version-session",
            "workspace-token"
        );

        assertThat(status.modelId()).isEqualTo(301L);
        assertThat(status.revisionId()).isEqualTo(1002L);
        var permission = ArgumentCaptor.forClass(
            com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission.class
        );
        verify(workspaceAccess).requireAccess(
            org.mockito.ArgumentMatchers.eq(503L),
            org.mockito.ArgumentMatchers.eq("workspace-token"),
            permission.capture()
        );
        assertThat(permission.getValue().actionCode()).isEqualTo("UPLOAD_VERSION");
    }

    @Test
    void finalizedNewModelStatusUsesFrozenIdentityFromFinalizationGateway() {
        ModelUploadSession session = newModelFinalizedSession();
        when(repository.findByProjectAndId(503L, "new-finalized-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(finalization.findFinalized(session)).thenReturn(Optional.of(
            finalizedUpload(session, 702L, 302L, 1001L, 1)
        ));

        CollaborationBimDtos.ModelUpload status = service.getStatus(
            503L,
            "new-finalized-session",
            "workspace-token"
        );

        assertThat(status.modelId()).isEqualTo(302L);
        assertThat(status.revisionId()).isEqualTo(1001L);
    }

    @Test
    void contentConsumesTicketOnceStreamsBytesAndRechecksStoredWorkspace() {
        ModelUploadSession session = existingSession(requestDigest());
        when(repository.findByProjectAndId(503L, "existing-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(tokenCodec.sha256("one-time-ticket")).thenReturn("submitted-hash");
        when(repository.consumeTicket(session, "submitted-hash", NOW)).thenReturn(true);
        InputStream content = new ByteArrayInputStream(new byte[1024]);
        when(stagedUploads.upload("existing-session", content, NOW)).thenReturn(
            new StagedUploadApplicationService.UploadResult(
                "existing-session", 880L, CHECKSUM, 1024L, "UPLOADED"
            )
        );
        when(workspaceAccess.requireSessionAccess(any(), any(), any(), any(), any(), any()))
            .thenReturn(context());

        CollaborationBimDtos.ModelUpload uploaded = service.uploadContent(
            503L,
            "existing-session",
            "workspace-token",
            "one-time-ticket",
            "application/x-rvt",
            1024L,
            content
        );

        assertThat(uploaded.status()).isEqualTo("UPLOADED");
        verify(stagedUploads).upload("existing-session", content, NOW);
        verify(workspaceAccess).requireSessionAccess(
            801L, 9L, 503L, 91L, 4L, session.requiredPermission()
        );
    }

    @Test
    void permissionRevokedDuringContentUploadAbortsAndCleansStagedObject() {
        ModelUploadSession session = existingSession(requestDigest());
        when(repository.findByProjectAndId(503L, "existing-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(tokenCodec.sha256("one-time-ticket")).thenReturn("submitted-hash");
        when(repository.consumeTicket(session, "submitted-hash", NOW)).thenReturn(true);
        InputStream content = new ByteArrayInputStream(new byte[1024]);
        when(stagedUploads.upload("existing-session", content, NOW)).thenReturn(
            new StagedUploadApplicationService.UploadResult(
                "existing-session", 880L, CHECKSUM, 1024L, "UPLOADED"
            )
        );
        when(workspaceAccess.requireSessionAccess(any(), any(), any(), any(), any(), any()))
            .thenThrow(new BusinessException(
                "COLLAB_ACTION_FORBIDDEN", "permission revoked", org.springframework.http.HttpStatus.FORBIDDEN
            ));
        when(repository.abortIfOpen(session, NOW)).thenReturn(true);

        assertThatThrownBy(() -> service.uploadContent(
            503L, "existing-session", "workspace-token", "one-time-ticket",
            "application/x-rvt", 1024L, content
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN"));

        verify(repository).abortIfOpen(session, NOW);
        verify(stagedUploads).cleanup("existing-session", NOW);
    }

    @Test
    void abortMarksOwnedOpenSessionBeforeStorageCleanup() {
        ModelUploadSession session = existingSession(requestDigest());
        when(repository.findByProjectAndId(503L, "existing-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(repository.abortIfOpen(session, NOW)).thenReturn(true);

        service.abort(503L, "existing-session", "workspace-token");

        verify(repository).abortIfOpen(session, NOW);
        verify(stagedUploads).cleanup("existing-session", NOW);
    }

    @Test
    void finalizeVersionRevalidatesStoredSessionAndDelegatesAtomicFinalization() {
        ModelUploadSession session = versionSession(ModelUploadSession.Status.UPLOADED);
        ModelUploadTargetGateway.ExistingModelTarget target =
            new ModelUploadTargetGateway.ExistingModelTarget(
                503L, 301L, 701L, "B2 结构模型", 51L
            );
        when(repository.findByProjectAndId(503L, "version-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(workspaceAccess.requireSessionAccess(any(), any(), any(), any(), any(), any()))
            .thenReturn(context());
        when(targets.requireVersionTarget(503L, 301L)).thenReturn(target);
        when(finalization.finalizeVersion(session, target)).thenReturn(
            finalizedUpload(session, 701L, 301L, 1002L, 2)
        );

        CollaborationBimDtos.FinalizedModelUpload finalized = service.finalizeUpload(
            503L,
            "version-session",
            "workspace-token"
        );

        assertThat(finalized.modelId()).isEqualTo(301L);
        assertThat(finalized.revisionId()).isEqualTo(1002L);
        verify(workspaceAccess).requireSessionAccess(
            801L, 9L, 503L, 91L, 4L, session.requiredPermission()
        );
    }

    @Test
    void finalizeVersionRejectsAFileTargetChangedAfterPrepare() {
        ModelUploadSession session = versionSession(ModelUploadSession.Status.UPLOADED);
        ModelUploadTargetGateway.ExistingModelTarget replacedTarget =
            new ModelUploadTargetGateway.ExistingModelTarget(
                503L, 301L, 702L, "B2 结构模型", 51L
            );
        when(repository.findByProjectAndId(503L, "version-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(workspaceAccess.requireSessionAccess(any(), any(), any(), any(), any(), any()))
            .thenReturn(context());
        when(targets.requireVersionTarget(503L, 301L)).thenReturn(replacedTarget);

        assertThatThrownBy(() -> service.finalizeUpload(
            503L,
            "version-session",
            "workspace-token"
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("COLLAB_UPLOAD_TARGET_CHANGED"));

        verify(finalization, never()).finalizeVersion(any(), any());
    }

    @Test
    void repeatedFinalizeReturnsFrozenResultWithoutRevalidatingMutableTarget() {
        ModelUploadSession session = versionSession(ModelUploadSession.Status.FINALIZED);
        when(repository.findByProjectAndId(503L, "version-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireAccess(any(), any(), any())).thenReturn(context());
        when(workspaceAccess.requireSessionAccess(any(), any(), any(), any(), any(), any()))
            .thenReturn(context());
        when(finalization.findFinalized(session)).thenReturn(Optional.of(
            finalizedUpload(session, 701L, 301L, 1002L, 2)
        ));

        CollaborationBimDtos.FinalizedModelUpload finalized = service.finalizeUpload(
            503L,
            "version-session",
            "workspace-token"
        );

        assertThat(finalized).isEqualTo(new CollaborationBimDtos.FinalizedModelUpload(301L, 1002L));
        verify(targets, never()).requireVersionTarget(any(), any());
        verify(finalization, never()).finalizeVersion(any(), any());
    }

    @Test
    void revokedStoredSessionIsAbortedAndCleanedBeforeFinalizeGateway() {
        ModelUploadSession session = versionSession(ModelUploadSession.Status.UPLOADED);
        when(repository.findByProjectAndId(503L, "version-session"))
            .thenReturn(Optional.of(session));
        when(workspaceAccess.requireSessionAccess(any(), any(), any(), any(), any(), any()))
            .thenThrow(new BusinessException(
                "COLLAB_SESSION_STALE", "membership revoked",
                org.springframework.http.HttpStatus.UNAUTHORIZED
            ));
        when(repository.abortIfOpen(session, NOW)).thenReturn(true);

        assertThatThrownBy(() -> service.finalizeUpload(
            503L,
            "version-session",
            "workspace-token"
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("COLLAB_SESSION_STALE"));

        verify(repository).abortIfOpen(session, NOW);
        verify(stagedUploads).cleanup("version-session", NOW);
        verify(finalization, never()).finalizeVersion(any(), any());
    }

    private static CollaborationBimDtos.PrepareModelUploadRequest request() {
        return new CollaborationBimDtos.PrepareModelUploadRequest(
            "new-model-1", "B2 结构模型", 51L, "首次上传", "model.rvt",
            "application/x-rvt", 1024L, "sha256:" + CHECKSUM
        );
    }

    private static ModelUploadSession existingSession(String digest) {
        return existingSessionWithContext(digest, 91L, 9L, 4L, 801L);
    }

    private static ModelUploadSession existingSessionWithContext(
        String digest,
        Long memberId,
        Long userId,
        long authVersion,
        Long workspaceSessionId
    ) {
        return new ModelUploadSession(
            "existing-session", 503L, null, memberId, userId, authVersion, workspaceSessionId,
            "new-model-1", digest, "B2 结构模型", 51L, "首次上传", "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, "old-hash", NOW.plusSeconds(100), null,
            ModelUploadSession.Status.PREPARED, NOW.plusSeconds(600), null, null, null
        );
    }

    private static String requestDigest() {
        return new ModelUploadRequestDigest().digest(new ModelUploadRequestDigest.CanonicalRequest(
            "NEW_MODEL", 503L, null, null, "B2 结构模型", 51L, "首次上传",
            "model.rvt", "application/x-rvt", 1024L, CHECKSUM
        ));
    }

    private static String versionRequestDigest(Long fileId) {
        return new ModelUploadRequestDigest().digest(new ModelUploadRequestDigest.CanonicalRequest(
            "MODEL_VERSION", 503L, 301L, fileId, "B2 结构模型", 51L, "结构调整",
            "model-v2.rvt", "application/x-rvt", 2048L, null
        ));
    }

    private static ModelUploadFinalizationGateway.FinalizedUpload finalizedUpload(
        ModelUploadSession session,
        Long fileId,
        Long modelId,
        Long revisionId,
        int revisionNumber
    ) {
        return new ModelUploadFinalizationGateway.FinalizedUpload(
            session.projectId(), fileId, modelId, revisionId, revisionNumber, session.id()
        );
    }

    private static ModelUploadSession versionSession(ModelUploadSession.Status status) {
        return new ModelUploadSession(
            "version-session", 503L, 301L, 91L, 9L, 4L, 801L,
            "model-301-v2", versionRequestDigest(701L), "B2 结构模型", 51L, "结构调整",
            "model-v2.rvt", "application/x-rvt", 2048L, null, "old-hash",
            NOW.plusSeconds(100), 880L, status, NOW.plusSeconds(600), NOW, null, null
        );
    }

    private static ModelUploadSession newModelFinalizedSession() {
        return new ModelUploadSession(
            "new-finalized-session", 503L, null, 91L, 9L, 4L, 801L,
            "new-model-finalized", requestDigest(), "B2 结构模型", 51L, "首次上传",
            "model.rvt", "application/x-rvt", 1024L, CHECKSUM, "used-hash",
            NOW, 881L, ModelUploadSession.Status.FINALIZED, NOW.plusSeconds(600), NOW,
            NOW.plusSeconds(10), null
        );
    }

    private static WorkspaceAccessContext context() {
        return new WorkspaceAccessContext(
            801L, 9L, 503L, 91L, ProjectMembership.MemberType.INTERNAL, 4L,
            NOW.plusSeconds(3600)
        );
    }
}
