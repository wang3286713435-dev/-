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
}
