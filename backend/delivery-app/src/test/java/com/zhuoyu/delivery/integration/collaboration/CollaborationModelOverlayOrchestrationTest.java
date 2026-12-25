package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.app.bimlw.BimLwV2FilePreviewApplicationService;
import com.zhuoyu.delivery.app.bimlw.TemporaryModelPublicationOrchestrator;
import com.zhuoyu.delivery.app.bimlw.TemporaryModelPublicationScheduler;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.CreateOverlayInput;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.DisciplineResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDisciplineRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.ResolvedSource;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.SourceKind;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactPublisher;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwLiveProgressTracker;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class CollaborationModelOverlayOrchestrationTest {

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }

    @Test
    void submitOverlayJobQueuesOnlyMissingLightweightModelsAndTriggersScheduler() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        DataHubBimLwV2FilePreviewSourceResolver sourceResolver = mock(DataHubBimLwV2FilePreviewSourceResolver.class);
        AssetDisciplineRepository disciplines = mock(AssetDisciplineRepository.class);
        TemporaryModelUploadPolicy temporaryProjects = mock(TemporaryModelUploadPolicy.class);
        BimLwV2ViewerStore viewerStore = mock(BimLwV2ViewerStore.class);
        BimOverlayPublicService overlayService = mock(BimOverlayPublicService.class);
        TemporaryModelPublicationOrchestrator tempOrch = mock(TemporaryModelPublicationOrchestrator.class);
        TemporaryModelPublicationScheduler tempSched = mock(TemporaryModelPublicationScheduler.class);

        when(temporaryProjects.isTemporary(844L)).thenReturn(true);
        when(disciplines.listByProject(844L)).thenReturn(List.of(
            new DisciplineResponse(1L, "ARCHITECTURE", "建筑", null, "BUILTIN", 1),
            new DisciplineResponse(2L, "STRUCTURE", "结构", null, "BUILTIN", 2)
        ));

        ResolvedSource src1 = new ResolvedSource(
            SourceKind.ELIGIBLE, 844L, "file-arch", "rev-1001", 101L, 1001L, 2001L, 3001L, 4001L,
            "sha1", 100L, "application/ifc", 3001L, "m-1", "r-1", null, null
        );
        ResolvedSource src2 = new ResolvedSource(
            SourceKind.ELIGIBLE, 844L, "file-struct", "rev-1002", 102L, 1002L, 2002L, 3002L, 4002L,
            "sha2", 200L, "application/ifc", null, null, "r-2", null, null
        );
        when(sourceResolver.resolve(844L, "file-arch", true)).thenReturn(src1);
        when(sourceResolver.resolve(844L, "file-struct", true)).thenReturn(src2);

        // src1 has PUBLISHED artifact; src2 has none yet.
        BimLwV2ViewerStore.ArtifactRecord artifact = new BimLwV2ViewerStore.ArtifactRecord(
            1L, "v1", ViewerArtifactCode.FRAGMENTS_MODEL, "application/octet-stream", 10L, "sha-frag"
        );
        when(viewerStore.listArtifacts(501L)).thenReturn(List.of(artifact));

        Instant now = Instant.parse("2026-12-25T08:00:00Z");
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            MapSqlParameterSource params = inv.getArgument(1, MapSqlParameterSource.class);
            if (sql.contains("FROM visualization_temp_model_publications") && sql.contains("file_id = :fileId")) {
                long fid = ((Number) params.getValue("fileId")).longValue();
                if (fid == 101L) {
                    return List.of(row("stage", "PUBLISHED", "artifact_set_id", 501L, "artifact_set_digest", "a".repeat(64)));
                }
                return List.of();
            }
            if (sql.contains("FROM visualization_temp_model_publications") && sql.contains("file_id IN")) {
                @SuppressWarnings("unchecked")
                List<Long> fids = (List<Long>) params.getValue("fileIds");
                if (fids.contains(101L)) {
                    return List.of(row(
                        "id", 1L, "publication_handle", "pub_1", "file_id", 101L, "revision_id", 1001L,
                        "bim_lw_job_id", null, "artifact_set_id", 501L, "artifact_set_digest", "a".repeat(64),
                        "stage", "PUBLISHED", "stage_message", "ok",
                        "cos_uploaded_at", Timestamp.from(now), "cos_cleaned_at", null
                    ));
                }
                return List.of(row(
                    "id", 2L, "publication_handle", "pub_2", "file_id", 102L, "revision_id", 1002L,
                    "bim_lw_job_id", 88L, "artifact_set_id", null, "artifact_set_digest", null,
                    "stage", "QUEUED", "stage_message", "已加入本机轻量化队列…",
                    "cos_uploaded_at", null, "cos_cleaned_at", null
                ));
            }
            if (sql.contains("FROM visualization_model_overlay_jobs") && sql.contains("job_handle = :jobHandle")) {
                String handle = String.valueOf(params.getValue("jobHandle"));
                return List.of(row(
                    "id", 7L, "job_handle", handle, "project_id", 844L,
                    "name", "建筑 + 结构叠图", "storey_label", "F2", "workspace_mode", "TEMPORARY",
                    "status", "PREPARING", "file_handles_json", "[\"file-arch\",\"file-struct\"]",
                    "reference_file_handle", "file-struct", "expiry_days", 14, "generate_qr", 1,
                    "total_member_count", 2, "ready_member_count", 1, "progress_percent", 50,
                    "stage_message", "已自动为 1 个待轻量化模型排队（1/2 就绪）…",
                    "failure_code", null, "failure_message", null, "overlay_handle", null,
                    "created_by", 1L, "created_at", Timestamp.from(now), "updated_at", Timestamp.from(now)
                ));
            }
            if (sql.contains("FROM data_file_resources") && sql.contains("id = :fileId")) {
                long fid = ((Number) params.getValue("fileId")).longValue();
                return fid == 101L
                    ? List.of(row("original_name", "2栋_建筑.ifc", "discipline", "ARCHITECTURE", "storey_label", "F2"))
                    : List.of(row("original_name", "2栋_结构.ifc", "discipline", "STRUCTURE", "storey_label", "F2"));
            }
            return List.of();
        });

        var adapter = new CollaborationModelOverlayGatewayAdapter(
            jdbc,
            sourceResolver,
            disciplines,
            temporaryProjects,
            viewerStore,
            overlayService,
            providerOf(mock(BimLwCosArtifactPublisher.class)),
            providerOf(mock(PublicBimLwPreviewReviewService.class)),
            new UnifiedFileOpaqueCodec(),
            new ObjectMapper(),
            providerOf(tempOrch),
            providerOf(tempSched),
            providerOf(mock(BimLwV2FilePreviewApplicationService.class)),
            providerOf(new BimLwLiveProgressTracker())
        );

        var result = adapter.submitOverlayJob(1L, 844L, new CreateOverlayInput(
            "建筑 + 结构叠图", "F2", List.of("file-arch", "file-struct"), "file-struct", 14, true
        ));

        assertThat(result.mode()).isEqualTo("QUEUED");
        assertThat(result.overlay()).isNull();
        assertThat(result.job()).isNotNull();
        assertThat(result.job().status()).isEqualTo("PREPARING");
        assertThat(result.job().totalMemberCount()).isEqualTo(2);
        assertThat(result.job().readyMemberCount()).isEqualTo(1);
        assertThat(result.job().members()).hasSize(2);
        assertThat(result.job().members().get(0).lightweightState()).isEqualTo("READY");
        assertThat(result.job().members().get(1).lightweightState()).isEqualTo("IN_PROGRESS");

        // Verify ONLY the missing model (file-struct) was submitted to TemporaryModelPublicationOrchestrator.
        ArgumentCaptor<CreateTemporaryPublicationRequest> reqCaptor =
            ArgumentCaptor.forClass(CreateTemporaryPublicationRequest.class);
        verify(tempOrch, times(1)).submit(eq(1L), eq(844L), reqCaptor.capture());
        assertThat(reqCaptor.getValue().fileId()).isEqualTo("file-struct");
        assertThat(reqCaptor.getValue().expectedSourceRevisionId()).isEqualTo("rev-1002");
        verify(tempSched, times(1)).triggerNow();
        verify(overlayService, times(0)).createOverlay(anyLong(), anyLong(), anyString(), any(), anyString(),
            any(Integer.class), any(Boolean.class), any(), any());
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}
