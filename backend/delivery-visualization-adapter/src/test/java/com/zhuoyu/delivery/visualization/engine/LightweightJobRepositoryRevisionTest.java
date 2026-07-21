package com.zhuoyu.delivery.visualization.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class LightweightJobRepositoryRevisionTest {

    @Test
    void reusableRevisionAwareJobMustMatchBothRevisionAndObjectVersion() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of());
        LightweightJobRepository repository = new LightweightJobRepository(jdbc);

        repository.findReusable(503L, 900L, 31L, 701L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameters = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).query(sql.capture(), parameters.capture(), any(RowMapper.class));
        assertThat(sql.getValue())
            .contains("source_revision_id = :sourceRevisionId")
            .contains("source_object_version_id = :sourceObjectVersionId");
        assertThat(parameters.getValue().getValue("sourceRevisionId")).isEqualTo(31L);
        assertThat(parameters.getValue().getValue("sourceObjectVersionId")).isEqualTo(701L);
    }

    @Test
    void legacyReuseCannotConsumeARevisionAwareJob() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of());
        LightweightJobRepository repository = new LightweightJobRepository(jdbc);

        repository.findReusable(503L, 900L, null, null);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(MapSqlParameterSource.class), any(RowMapper.class));
        assertThat(sql.getValue()).contains("source_revision_id IS NULL");
    }
}
