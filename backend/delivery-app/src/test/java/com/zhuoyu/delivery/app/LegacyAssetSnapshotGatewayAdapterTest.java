package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.integration.collaboration.LegacyAssetSnapshotGatewayAdapter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class LegacyAssetSnapshotGatewayAdapterTest {

    @Test
    void resolvesTheOnlyActiveObjectVersionWithinTheRequestedProjectAndFile() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(List.of(
            Map.of("object_version_id", 77L, "checksum", "sha256:fixed")
        ));

        var target = new LegacyAssetSnapshotGatewayAdapter(jdbc).resolveCurrent(503L, 936L);

        assertThat(target).isNotNull();
        assertThat(target.projectId()).isEqualTo(503L);
        assertThat(target.fileId()).isEqualTo(936L);
        assertThat(target.objectVersionId()).isEqualTo(77L);
        assertThat(target.checksum()).isEqualTo("fixed");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameters = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).queryForList(sql.capture(), parameters.capture());
        assertThat(sql.getValue())
            .contains("f.project_id = :projectId")
            .contains("f.id = :fileId")
            .contains("ov.active = 1")
            .contains("ov.storage_state = 'OBJECT_STORED'")
            .contains("so.storage_state = 'OBJECT_STORED'")
            .contains("LIMIT 2");
        assertThat(parameters.getValue().getValue("projectId")).isEqualTo(503L);
        assertThat(parameters.getValue().getValue("fileId")).isEqualTo(936L);
    }

    @Test
    void returnsNoSnapshotWhenTheFileHasNoActiveObjectVersion() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(List.of());

        assertThat(new LegacyAssetSnapshotGatewayAdapter(jdbc).resolveCurrent(503L, 936L)).isNull();
    }

    @Test
    void failsClosedWhenMoreThanOneActiveObjectVersionExists() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(List.of(
            Map.of("object_version_id", 77L, "checksum", "sha256:first"),
            Map.of("object_version_id", 78L, "checksum", "sha256:second")
        ));

        assertThat(new LegacyAssetSnapshotGatewayAdapter(jdbc).resolveCurrent(503L, 936L)).isNull();
    }

    @Test
    void failsClosedWhenTheFixedVersionHasNoChecksum() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(List.of(
            Map.of("object_version_id", 77L, "checksum", " ")
        ));

        assertThat(new LegacyAssetSnapshotGatewayAdapter(jdbc).resolveCurrent(503L, 936L)).isNull();
    }
}
