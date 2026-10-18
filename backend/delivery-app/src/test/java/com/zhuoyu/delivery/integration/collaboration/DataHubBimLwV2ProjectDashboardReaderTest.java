package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.app.bimlw.BimLwV2SubmissionProperties;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwItemState;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwSourceFormat;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class DataHubBimLwV2ProjectDashboardReaderTest {

    @Test
    void readsAnEmptyProjectWithoutInventingCountsOrProgress() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(List.of(Map.of(
                "namespace_key", "0123456789abcdef0123456789abcdef",
                "storage_mode", "OBJECT_PRIMARY"
            )));
        when(jdbc.query(
            anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)
        )).thenReturn(List.of());
        BimLwV2SubmissionProperties properties = new BimLwV2SubmissionProperties();
        DataHubBimLwV2ProjectDashboardReader reader =
            new DataHubBimLwV2ProjectDashboardReader(
                jdbc, new UnifiedFileOpaqueCodec(), properties
            );

        var result = reader.read(
            505L, null, 50, Set.of(ModelPreviewAction.values())
        );

        assertThat(result.projectId()).isEqualTo("505");
        assertThat(result.items()).isEmpty();
        assertThat(result.summary().ifcTotal()).isZero();
        assertThat(result.hasMore()).isFalse();
    }

    @Test
    void queuedHistoricalJobWithoutFirstQueuedTimeKeepsQueueMetadataUnknown() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(List.of(Map.of(
                "namespace_key", "0123456789abcdef0123456789abcdef",
                "storage_mode", "OBJECT_PRIMARY"
            )));
        Map<String, Object> values = queuedRowWithoutFirstQueuedAt();
        ResultSet row = mock(ResultSet.class);
        when(row.getObject(anyString()))
            .thenAnswer(call -> values.get(call.getArgument(0, String.class)));
        when(row.getTimestamp(anyString())).thenReturn(null);
        when(jdbc.query(
            anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)
        )).thenAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(2, RowMapper.class);
            return List.of(mapper.mapRow(row, 0));
        });
        BimLwV2SubmissionProperties properties = new BimLwV2SubmissionProperties();
        properties.setEnabled(true);
        DataHubBimLwV2ProjectDashboardReader reader =
            new DataHubBimLwV2ProjectDashboardReader(
                jdbc, new UnifiedFileOpaqueCodec(), properties
            );

        var item = reader.read(
            505L, null, 50, Set.of(ModelPreviewAction.values())
        ).items().getFirst();

        assertThat(item.state()).isEqualTo(ProjectBimLwItemState.QUEUED);
        assertThat(item.queuePosition()).isNull();
        assertThat(item.priorityClass()).isNull();
        assertThat(item.requestOrigin()).isNull();
        assertThat(item.firstQueuedAt()).isNull();
        assertThat(item.queuedForSeconds()).isNull();
    }

    @Test
    void classifiesOnlyPersistedAndAdmittedExecutionStatesAsActive() {
        assertThat(state(ProjectBimLwSourceFormat.RVT, true, false, null, false, true))
            .isEqualTo(ProjectBimLwItemState.UNSUPPORTED);
        assertThat(state(ProjectBimLwSourceFormat.IFC, false, false, null, false, true))
            .isEqualTo(ProjectBimLwItemState.SOURCE_NOT_READY);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, true, null, false, false))
            .isEqualTo(ProjectBimLwItemState.READY);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, null, false, true))
            .isEqualTo(ProjectBimLwItemState.NOT_LIGHTWEIGHTED);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, "PENDING", false, true))
            .isEqualTo(ProjectBimLwItemState.QUEUE_PAUSED);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, "PENDING", true, true))
            .isEqualTo(ProjectBimLwItemState.QUEUED);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, "RUNNING", true, true))
            .isEqualTo(ProjectBimLwItemState.RUNNING);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, "FINAL_FAILED", true, true))
            .isEqualTo(ProjectBimLwItemState.FAILED);
    }

    @Test
    void dashboardReadsPersistedAttemptTelemetryWithoutStatusInference() {
        String source = readSource(DataHubBimLwV2ProjectDashboardReader.class);

        assertThat(source).contains(
            "attempt.detail_phase",
            "attempt.progress_basis_points",
            "attempt.progress_completed_units",
            "attempt.progress_total_units",
            "attempt.progress_loaded_bytes",
            "attempt.progress_total_bytes",
            "attempt.progress_updated_at"
        ).doesNotContain("active ? phase(effectiveJobStatus)")
            .doesNotContain("private static String phase(String status)");
    }

    private static ProjectBimLwItemState state(
        ProjectBimLwSourceFormat format,
        boolean exact,
        boolean ready,
        String jobStatus,
        boolean admitted,
        boolean submissionEnabled
    ) {
        return DataHubBimLwV2ProjectDashboardReader.state(
            format, exact, ready, jobStatus, admitted, submissionEnabled
        );
    }

    private static Map<String, Object> queuedRowWithoutFirstQueuedAt() {
        String checksum = "a".repeat(64);
        Map<String, Object> row = new HashMap<>();
        row.put("file_id", 18_496L);
        row.put("asset_uuid", "11111111-1111-4111-8111-111111111111");
        row.put("file_name", "legacy-requeued.ifc");
        row.put("file_kind", "MODEL");
        row.put("file_mime_type", "application/ifc");
        row.put("process_status", "PROCESSED");
        row.put("source_state", "SOURCE_ACTIVE");
        row.put("revision_id", 73_342L);
        row.put("revision_name", "legacy-requeued.ifc");
        row.put("revision_mime_type", "application/ifc");
        row.put("revision_status", "READY");
        row.put("revision_checksum", checksum);
        row.put("revision_size_bytes", 128L);
        row.put("revision_object_id", 61_965L);
        row.put("object_version_id", 11_459L);
        row.put("version_checksum", checksum);
        row.put("version_size_bytes", 128L);
        row.put("version_storage_state", "OBJECT_STORED");
        row.put("version_active", 1);
        row.put("storage_object_id", 11_459L);
        row.put("object_provider", "MINIO");
        row.put("object_checksum", checksum);
        row.put("object_size_bytes", 128L);
        row.put("object_storage_state", "OBJECT_STORED");
        row.put("model_id", 77L);
        row.put("job_id", 4L);
        row.put("job_status", "PENDING");
        row.put("priority_class", "AUTO_NORMAL");
        row.put("request_origin", "AUTO");
        row.put("queue_position", 1);
        row.put("admission_status", "APPROVED");
        row.put("cohort_status", "APPROVED");
        row.put("project_rollout_status", "ALLOWED");
        return row;
    }

    private static String readSource(Class<?> type) {
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/",
                type.getName().replace('.', '/') + ".java"
            ));
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
