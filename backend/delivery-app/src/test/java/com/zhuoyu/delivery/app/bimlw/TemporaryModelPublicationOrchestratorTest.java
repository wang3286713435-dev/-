package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.ResolvedSource;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.SourceKind;
import com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewState;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewShare;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader.ExactSource;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader.JobSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactPublisher;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactPublisher.CosManifestItem;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactPublisher.PublishResult;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareService;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwViewerVersionVerifier;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwViewerVersionVerifier.VerificationResult;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationProperties;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationStage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class TemporaryModelPublicationOrchestratorTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final String DIGEST = "a".repeat(64);
    private static final String BUILD_ID = "viewer-0.4.0-20ac7aea8c8d9dcc";

    private final TemporaryModelUploadPolicy temporaryProjects = mock(TemporaryModelUploadPolicy.class);
    private final DataHubBimLwV2FilePreviewSourceResolver sources = mock(DataHubBimLwV2FilePreviewSourceResolver.class);
    private final BimLwV2FilePreviewApplicationService filePreviewService = mock(BimLwV2FilePreviewApplicationService.class);
    private final BimLwV2FilePreviewJobReader jobs = mock(BimLwV2FilePreviewJobReader.class);
    private final BimLwCosArtifactPublisher cosPublisher = mock(BimLwCosArtifactPublisher.class);
    private final BimLwViewerVersionVerifier viewerVerifier = mock(BimLwViewerVersionVerifier.class);
    private final BimLwPreviewShareService previewShares = mock(BimLwPreviewShareService.class);
    private final TemporaryModelPublicationStore store = mock(TemporaryModelPublicationStore.class);
    private final AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
    private final UnifiedFileOpaqueCodec fileCodec = new UnifiedFileOpaqueCodec();
    private NamedParameterJdbcTemplate jdbc;
    private TemporaryModelPublicationProperties properties;
    private TemporaryModelPublicationOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource(
            "jdbc:h2:mem:temp_orch_" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa", ""
        );
        jdbc = new NamedParameterJdbcTemplate(ds);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE data_file_resources (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                asset_uuid VARCHAR(64) NOT NULL,
                original_name VARCHAR(512) NOT NULL,
                deleted TINYINT(1) NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0,
                logical_quarantine_record_id BIGINT NULL,
                process_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE'
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE data_file_revisions (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                file_id BIGINT NOT NULL,
                version_label VARCHAR(128) NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE data_project_storage_workspaces (
                project_id BIGINT NOT NULL,
                namespace_key VARCHAR(64) NOT NULL,
                storage_mode VARCHAR(32) NOT NULL,
                deleted TINYINT(1) NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE visualization_bim_lw_ready_pointers (
                id BIGINT PRIMARY KEY AUTO_INCREMENT,
                project_id BIGINT NOT NULL,
                model_id BIGINT NOT NULL,
                file_id BIGINT NOT NULL,
                revision_id BIGINT NOT NULL,
                desired_profile VARCHAR(32) NOT NULL,
                readiness_level VARCHAR(32) NOT NULL,
                current_artifact_set_id BIGINT NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE visualization_bim_lw_artifact_sets (
                id BIGINT PRIMARY KEY,
                artifact_set_digest VARCHAR(64) NOT NULL,
                status VARCHAR(32) NOT NULL,
                ready_at TIMESTAMP NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE visualization_bim_lw_jobs (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                model_id BIGINT NOT NULL,
                file_id BIGINT NOT NULL,
                revision_id BIGINT NOT NULL,
                source_object_version_id BIGINT NOT NULL,
                desired_profile VARCHAR(32) NOT NULL,
                status VARCHAR(32) NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE visualization_bim_lw_attempts (
                id BIGINT PRIMARY KEY,
                job_id BIGINT NOT NULL,
                attempt_no INT NOT NULL,
                failure_code VARCHAR(64) NULL,
                failure_message VARCHAR(512) NULL
            )
            """);
        jdbc.getJdbcTemplate().execute(
            "INSERT INTO data_file_resources (id, project_id, asset_uuid, original_name) VALUES (1001, 505, '11111111-1111-1111-1111-111111111111', 'tower.ifc')"
        );
        jdbc.getJdbcTemplate().execute("INSERT INTO data_file_revisions VALUES (2001, 505, 1001, 'v2')");
        jdbc.getJdbcTemplate().execute("INSERT INTO data_project_storage_workspaces VALUES (505, '"
            + "a".repeat(32) + "', 'OBJECT_PRIMARY', 0, 0)");

        properties = new TemporaryModelPublicationProperties();
        properties.setExpectedViewerBuildId(BUILD_ID);
        orchestrator = new TemporaryModelPublicationOrchestrator(
            temporaryProjects, sources, filePreviewService, jobs, cosPublisher,
            viewerVerifier, previewShares, store, properties, fileCodec, jdbc, audit,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        when(temporaryProjects.isTemporary(505L)).thenReturn(true);
    }

    @Test
    void submitStartsQueuedJobWhenNoReadyArtifactsExist() {
        String fileId = fileCodec.fileHandle(java.util.UUID.randomUUID().toString(), FileDirectoryIdentityMode.CANONICAL);
        String revId = fileCodec.revisionHandle("a".repeat(32), 2001L, FileDirectoryIdentityMode.CANONICAL);
        ResolvedSource eligible = new ResolvedSource(
            SourceKind.ELIGIBLE, 505L, fileId, revId, 1001L, 2001L, 5001L, 3001L, 7001L,
            "1".repeat(64), 1024L, "application/ifc", 74L, null, null, null, null
        );
        when(sources.resolve(505L, fileId, true)).thenReturn(eligible);
        when(store.findLatestForSource(505L, 1001L, 2001L)).thenReturn(Optional.empty());
        when(filePreviewService.open(81L, 505L, fileId,
            Set.of(ModelPreviewAction.VIEW_MODEL, ModelPreviewAction.SUBMIT_LIGHTWEIGHT, ModelPreviewAction.RETRY_LIGHTWEIGHT), revId))
            .thenReturn(new FileModelPreviewResult(
                "505", fileId, revId, ModelPreviewState.QUEUED,
                Set.of(ModelPreviewAction.VIEW_MODEL),
                "bmm_" + "1".repeat(32), "bmr_" + "1".repeat(32), "bmj_" + "1".repeat(32),
                2000, null, null, null, null, null, null, null, null,
                null, null, null
            ));
        when(jobs.find(any(ExactSource.class))).thenReturn(Optional.of(
            new JobSnapshot(11L, 74L, 2001L, "PENDING", null, null, false)
        ));
        PublicationRecord inserted = record(PublicationStage.QUEUED, null, null, null, null);
        when(store.insert(any())).thenReturn(inserted);

        TemporaryPublicationItem item = orchestrator.submit(
            81L, 505L, new CreateTemporaryPublicationRequest(fileId, revId, 7, true)
        );

        assertThat(item.stage()).isEqualTo("QUEUED");
        assertThat(item.modelName()).isEqualTo("tower.ifc");
        verify(store).insert(any());
    }

    @Test
    void advanceSingleUploadsCosAndVerifiesViewerBeforePublishingShare() {
        PublicationRecord uploading = record(PublicationStage.UPLOADING_COS, 91L, DIGEST, null, null);
        when(cosPublisher.publish(505L, 91L, DIGEST)).thenReturn(new PublishResult(
            "collab/v1/temp-bim/505/" + DIGEST,
            List.of(new CosManifestItem("FRAGMENTS_MODEL", "collab/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL",
                "application/octet-stream", 100L, "2".repeat(64))),
            "[{\"artifactCode\":\"FRAGMENTS_MODEL\"}]"
        ));

        orchestrator.advanceSingle(uploading);

        verify(store).markCosUploaded(
            eq(uploading.id()), eq(uploading.rowVersion()),
            eq("collab/v1/temp-bim/505/" + DIGEST),
            eq("[{\"artifactCode\":\"FRAGMENTS_MODEL\"}]"),
            eq(NOW), anyString()
        );

        PublicationRecord verifying = record(
            PublicationStage.VERIFYING_VIEWER, 91L, DIGEST,
            "[{\"artifactCode\":\"FRAGMENTS_MODEL\"}]", NOW
        );
        when(viewerVerifier.verify()).thenReturn(new VerificationResult(
            true, BUILD_ID, BUILD_ID, NOW, null, "ok"
        ));
        Instant expectedExpiry = NOW.plusSeconds(7 * 86400L);
        String shareId = "bmshare_" + "1".repeat(64);
        when(previewShares.createOrReuse(81L, 505L, 74L, 2001L, expectedExpiry)).thenReturn(
            new PreviewShare(
                shareId,
                "https://viewer.zhuoyusmart.top/public/model-preview#tok123",
                "v2", expectedExpiry, NOW, true
            )
        );

        orchestrator.advanceSingle(verifying);

        verify(store).markPublished(
            eq(verifying.id()), eq(verifying.rowVersion()), eq(shareId),
            eq(BUILD_ID), eq(BUILD_ID), eq(NOW),
            eq("https://viewer.zhuoyusmart.top/public/model-preview#tok123"),
            eq(expectedExpiry), eq(expectedExpiry.plusSeconds(7 * 86400L)),
            eq(true), eq(7), anyString()
        );
    }

    @Test
    void advanceViewerVerificationMarksFailedWhenViewerBuildMismatches() {
        PublicationRecord verifying = record(
            PublicationStage.VERIFYING_VIEWER, 91L, DIGEST,
            "[{\"artifactCode\":\"FRAGMENTS_MODEL\"}]", NOW
        );
        when(viewerVerifier.verify()).thenReturn(new VerificationResult(
            false, BUILD_ID, "viewer-0.3.0-wrong", NOW,
            "VIEWER_VERSION_MISMATCH", "Viewer 版本校验未通过"
        ));

        orchestrator.advanceSingle(verifying);

        verify(store).markFailed(
            verifying.id(), verifying.rowVersion(),
            "VIEWER_VERSION_MISMATCH", "Viewer 版本校验未通过"
        );
    }

    @Test
    void expireAndCleanupCosMarksExpiredLinksAndDeletesGraceExpiredCosObjects() {
        PublicationRecord dueExpiry = record(PublicationStage.PUBLISHED, 91L, DIGEST, "[{\"artifactCode\":\"FRAGMENTS_MODEL\"}]", NOW);
        PublicationRecord dueCleanup = record(PublicationStage.EXPIRED, 91L, DIGEST, "[{\"artifactCode\":\"FRAGMENTS_MODEL\"}]", NOW);
        when(store.listPublishedPastExpiry(NOW, 50)).thenReturn(List.of(dueExpiry));
        when(store.listExpiredReadyForCosCleanup(NOW, 20)).thenReturn(List.of(dueCleanup));

        orchestrator.expireAndCleanupCos();

        verify(store).markExpired(dueExpiry.id(), dueExpiry.rowVersion(), "预览链接已过期");
        verify(cosPublisher).deletePublishedArtifacts("[{\"artifactCode\":\"FRAGMENTS_MODEL\"}]");
        verify(store).markCosCleaned(dueCleanup.id(), dueCleanup.rowVersion(), NOW);
    }

    @Test
    void advanceSingleFallsBackToLocalMinioWhenCosFailsAndFallbackEnabled() {
        assertThat(properties.isFallbackToLocalOnCosFailure()).isTrue();
        PublicationRecord uploading = record(PublicationStage.UPLOADING_COS, 91L, DIGEST, null, null);
        when(cosPublisher.publish(505L, 91L, DIGEST)).thenThrow(new RuntimeException("cos unreachable"));

        orchestrator.advanceSingle(uploading);

        verify(store).markCosUploaded(
            eq(uploading.id()), eq(uploading.rowVersion()),
            eq(null), eq(null), eq(NOW),
            org.mockito.ArgumentMatchers.contains("内网高速直连通道")
        );
    }

    @Test
    void advanceSingleMarksFailedWhenCosFailsAndFallbackDisabled() {
        properties.setFallbackToLocalOnCosFailure(false);
        PublicationRecord uploading = record(PublicationStage.UPLOADING_COS, 91L, DIGEST, null, null);
        when(cosPublisher.publish(505L, 91L, DIGEST)).thenThrow(new RuntimeException("cos unreachable"));

        orchestrator.advanceSingle(uploading);

        verify(store).markFailed(
            eq(uploading.id()), eq(uploading.rowVersion()),
            eq("COS_UPLOAD_FAILED"),
            org.mockito.ArgumentMatchers.contains("上传 COS 失败")
        );
    }

    @Test
    void advanceConversionMarksFailedOnRetryableFailed() {
        jdbc.getJdbcTemplate().execute(
            "INSERT INTO visualization_bim_lw_jobs VALUES (11, 505, 74, 1001, 2001, 3001, 'BIM_VIEW', 'RETRYABLE_FAILED')"
        );
        jdbc.getJdbcTemplate().execute(
            "INSERT INTO visualization_bim_lw_attempts VALUES (17, 11, 1, 'BIM_LW_MAC_IFC_CONVERTER_EXIT', 'converter failed')"
        );
        PublicationRecord converting = record(PublicationStage.CONVERTING, null, null, null, null);

        orchestrator.advanceSingle(converting);

        verify(store).markFailed(
            eq(converting.id()), eq(converting.rowVersion()),
            eq("BIM_LW_MAC_IFC_CONVERTER_EXIT"),
            org.mockito.ArgumentMatchers.contains("可重试")
        );
    }

    @Test
    void republishCallsRetryWhenOpenReturnsRetryableFailed() {
        String fileId = fileCodec.fileHandle("11111111-1111-1111-1111-111111111111", FileDirectoryIdentityMode.CANONICAL);
        String revId = fileCodec.revisionHandle("a".repeat(32), 2001L, FileDirectoryIdentityMode.CANONICAL);
        Set<ModelPreviewAction> expectedActions = Set.of(
            ModelPreviewAction.VIEW_MODEL, ModelPreviewAction.SUBMIT_LIGHTWEIGHT, ModelPreviewAction.RETRY_LIGHTWEIGHT
        );
        String handle = "tmppub_" + "1".repeat(32);
        PublicationRecord failed = record(PublicationStage.FAILED, null, null, null, null);
        when(store.findByHandle(505L, handle)).thenReturn(Optional.of(failed));
        FileModelPreviewResult retryableFailed = new FileModelPreviewResult(
            "505", fileId, revId, ModelPreviewState.FAILED,
            Set.of(ModelPreviewAction.VIEW_MODEL, ModelPreviewAction.RETRY_LIGHTWEIGHT),
            "bmm_" + "1".repeat(32), "bmr_" + "1".repeat(32), "bmj_" + "1".repeat(32),
            null, null, null, null, null, null, null, null, null,
            "BIM_LW_MAC_IFC_CONVERTER_EXIT", "failed", null
        );
        FileModelPreviewResult queued = new FileModelPreviewResult(
            "505", fileId, revId, ModelPreviewState.QUEUED,
            Set.of(ModelPreviewAction.VIEW_MODEL),
            "bmm_" + "1".repeat(32), "bmr_" + "1".repeat(32), "bmj_" + "2".repeat(32),
            2000, null, null, null, null, null, null, null, null,
            null, null, null
        );
        when(filePreviewService.open(81L, 505L, fileId, expectedActions, revId)).thenReturn(retryableFailed);
        when(filePreviewService.retry(81L, 505L, fileId, expectedActions, revId)).thenReturn(queued);
        ResolvedSource eligible = new ResolvedSource(
            SourceKind.ELIGIBLE, 505L, fileId, revId, 1001L, 2001L, 5001L, 3001L, 7001L,
            "1".repeat(64), 1024L, "application/ifc", 74L, null, null, null, null
        );
        when(sources.resolve(505L, fileId, true)).thenReturn(eligible);
        when(jobs.find(any(ExactSource.class))).thenReturn(Optional.of(
            new JobSnapshot(22L, 74L, 2001L, "PENDING", null, null, false)
        ));
        when(store.restartForRenewOrRepublish(
            eq(1L), eq(1L), eq(PublicationStage.QUEUED), anyString(), eq(7), eq(true),
            eq(22L), eq(null), eq(null), eq(true)
        )).thenReturn(true);

        TemporaryPublicationItem item = orchestrator.republish(
            81L, 505L, handle, new RenewTemporaryPublicationRequest(7, true)
        );

        assertThat(item.stage()).isEqualTo("FAILED");
        verify(filePreviewService).retry(81L, 505L, fileId, expectedActions, revId);
        verify(store).restartForRenewOrRepublish(
            eq(1L), eq(1L), eq(PublicationStage.QUEUED), anyString(), eq(7), eq(true),
            eq(22L), eq(null), eq(null), eq(true)
        );
    }

    @Test
    void listExcludesPublicationsWhoseSourceFileIsDeletedOrQuarantined() {
        jdbc.getJdbcTemplate().execute(
            "INSERT INTO data_file_resources (id, project_id, asset_uuid, original_name, deleted, delete_token, logical_quarantine_record_id, process_status) "
                + "VALUES (1002, 505, '22222222-2222-2222-2222-222222222222', 'trashed.ifc', 0, 1002, 99, 'QUARANTINED')"
        );
        jdbc.getJdbcTemplate().execute(
            "INSERT INTO data_file_resources (id, project_id, asset_uuid, original_name, deleted, delete_token, logical_quarantine_record_id, process_status) "
                + "VALUES (1003, 505, '33333333-3333-3333-3333-333333333333', 'deleted.ifc', 1, 1003, NULL, 'DELETED')"
        );
        PublicationRecord activeFailed = recordForFile(1L, "tmppub_" + "a".repeat(32), 1001L, "tower.ifc", PublicationStage.FAILED);
        PublicationRecord quarantinedFailed = recordForFile(2L, "tmppub_" + "b".repeat(32), 1002L, "trashed.ifc", PublicationStage.FAILED);
        PublicationRecord deletedFailed = recordForFile(3L, "tmppub_" + "c".repeat(32), 1003L, "deleted.ifc", PublicationStage.FAILED);
        PublicationRecord missingFileFailed = recordForFile(4L, "tmppub_" + "d".repeat(32), 1004L, "missing.ifc", PublicationStage.FAILED);
        when(store.listByProject(505L, 200)).thenReturn(
            List.of(activeFailed, quarantinedFailed, deletedFailed, missingFileFailed)
        );

        TemporaryPublicationListResponse response = orchestrator.list(505L);

        assertThat(response.inProgressItems()).hasSize(1);
        assertThat(response.inProgressItems().getFirst().modelName()).isEqualTo("tower.ifc");
        assertThat(response.activeItems()).isEmpty();
        assertThat(response.expiredItems()).isEmpty();
    }

    @Test
    void republishRejectsDeletedSourceFileWithSourceDeletedError() {
        jdbc.getJdbcTemplate().execute(
            "UPDATE data_file_resources SET delete_token = 1001, logical_quarantine_record_id = 88, process_status = 'QUARANTINED' WHERE id = 1001"
        );
        String handle = "tmppub_" + "2".repeat(32);
        PublicationRecord failed = record(PublicationStage.FAILED, null, null, null, null);
        when(store.findByHandle(505L, handle)).thenReturn(Optional.of(failed));

        assertThatThrownBy(() -> orchestrator.republish(
            81L, 505L, handle, new RenewTemporaryPublicationRequest(7, true)
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo("TEMP_PUBLICATION_SOURCE_DELETED"));
    }

    @Test
    void advanceConversionMarksFailedWhenSourceFileDeleted() {
        jdbc.getJdbcTemplate().execute(
            "UPDATE data_file_resources SET deleted = 1, delete_token = 1001, process_status = 'DELETED' WHERE id = 1001"
        );
        PublicationRecord converting = record(PublicationStage.CONVERTING, null, null, null, null);

        orchestrator.advanceSingle(converting);

        verify(store).markFailed(
            eq(converting.id()), eq(converting.rowVersion()),
            eq("TEMP_PUBLICATION_SOURCE_DELETED"),
            org.mockito.ArgumentMatchers.contains("已删除")
        );
    }

    private static PublicationRecord recordForFile(
        long id,
        String handle,
        long fileId,
        String modelName,
        PublicationStage stage
    ) {
        return new PublicationRecord(
            id, handle, 505L, fileId, 2001L, 3001L, 74L,
            modelName, "v1", 11L, null, null,
            null, 7, true, stage, "msg", "BIM_LW_MAC_IFC_CONVERTER_EXIT",
            null, null, null, null, null,
            BUILD_ID, null, null, null, null, 81L, 1L, NOW, NOW
        );
    }

    @Test
    void deleteRevokesShareCleansUnreferencedCosAndRemovesRecord() {
        String handle = "tmppub_" + "a".repeat(32);
        String manifest = "[{\"artifactCode\":\"FRAGMENTS_MODEL\",\"objectRef\":\"temp-bim/505/f\"}]";
        PublicationRecord published = new PublicationRecord(
            7L, handle, 505L, 1001L, 2001L, 3001L, 74L,
            "tower.ifc", "v2", 11L, 91L, DIGEST,
            "bmshare_0123456789abcdef0123456789abcdef", 7, true,
            PublicationStage.PUBLISHED, "已发布", null,
            "collab/v1/temp-bim/505/" + DIGEST, manifest, NOW, NOW.plusSeconds(86400), null,
            BUILD_ID, BUILD_ID, NOW, "https://viewer.zhuoyusmart.top/public/model-preview#tok",
            NOW.plusSeconds(86400), 81L, 3L, NOW, NOW
        );
        when(store.findByHandle(505L, handle)).thenReturn(Optional.of(published));
        when(store.hasOtherActiveCosReference(505L, DIGEST, 7L)).thenReturn(false);
        when(store.deleteById(7L, 505L, 3L)).thenReturn(true);

        var result = orchestrator.delete(81L, 505L, handle);

        assertThat(result.publicationId()).isEqualTo(handle);
        assertThat(result.shareRevoked()).isTrue();
        assertThat(result.cosCleaned()).isTrue();
        verify(previewShares).revoke(81L, 505L, "bmshare_0123456789abcdef0123456789abcdef");
        verify(cosPublisher).deletePublishedArtifacts(manifest);
        verify(store).deleteById(7L, 505L, 3L);
    }

    @Test
    void deletePreservesCosWhenAnotherPublicationSharesSameDigest() {
        String handle = "tmppub_" + "b".repeat(32);
        String manifest = "[{\"artifactCode\":\"FRAGMENTS_MODEL\",\"objectRef\":\"temp-bim/505/f\"}]";
        PublicationRecord published = new PublicationRecord(
            8L, handle, 505L, 1001L, 2001L, 3001L, 74L,
            "tower.ifc", "v2", 11L, 91L, DIGEST,
            null, 7, true, PublicationStage.PUBLISHED, "已发布", null,
            "collab/v1/temp-bim/505/" + DIGEST, manifest, NOW, NOW.plusSeconds(86400), null,
            BUILD_ID, BUILD_ID, NOW, null, NOW.plusSeconds(86400), 81L, 2L, NOW, NOW
        );
        when(store.findByHandle(505L, handle)).thenReturn(Optional.of(published));
        when(store.hasOtherActiveCosReference(505L, DIGEST, 8L)).thenReturn(true);
        when(store.deleteById(8L, 505L, 2L)).thenReturn(true);

        var result = orchestrator.delete(81L, 505L, handle);

        assertThat(result.cosCleaned()).isFalse();
        org.mockito.Mockito.verify(cosPublisher, org.mockito.Mockito.never()).deletePublishedArtifacts(anyString());
        verify(store).deleteById(8L, 505L, 2L);
    }

    @Test
    void deleteRejectsPublicationCurrentlyUploadingToCos() {
        String handle = "tmppub_" + "c".repeat(32);
        PublicationRecord uploading = new PublicationRecord(
            9L, handle, 505L, 1001L, 2001L, 3001L, 74L,
            "tower.ifc", "v2", 11L, 91L, DIGEST,
            null, 7, true, PublicationStage.UPLOADING_COS, "上传中", null,
            null, null, null, null, null,
            BUILD_ID, null, null, null, null, 81L, 1L, NOW, NOW
        );
        when(store.findByHandle(505L, handle)).thenReturn(Optional.of(uploading));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> orchestrator.delete(81L, 505L, handle))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .extracting(ex -> ((com.zhuoyu.delivery.shared.exception.BusinessException) ex).getCode())
            .isEqualTo("TEMP_PUBLICATION_BUSY");
    }

    private static PublicationRecord record(
        PublicationStage stage,
        Long artifactSetId,
        String digest,
        String manifestJson,
        Instant cosUploadedAt
    ) {
        return new PublicationRecord(
            1L, "tpub_1", 505L, 1001L, 2001L, 3001L, 74L,
            "tower.ifc", "v2", 11L, artifactSetId, digest,
            null, 7, true, stage, "msg", null,
            cosUploadedAt != null ? "collab/v1/temp-bim/505/" + digest : null,
            manifestJson, cosUploadedAt, null, null,
            BUILD_ID, null, null, null, null, 81L, 1L, NOW, NOW
        );
    }
}
