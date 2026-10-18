package com.zhuoyu.delivery.datasteward.asset.repository;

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

class BimAssetRepositoryProjectAccessTest {

    @Test
    void aggregatesMultipleRolesBeforeJoiningProjects() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of());

        new BimAssetRepository(jdbc).listProjects(7L, null);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(MapSqlParameterSource.class), any(RowMapper.class));
        assertThat(sql.getValue())
            .contains("GROUP BY upr.user_id, upr.project_id")
            .contains("MAX(CASE WHEN cr.code = 'PROJECT_ADMIN' THEN 1 ELSE 0 END)")
            .contains("access.current_role_code")
            .doesNotContain("cr.code AS current_role_code");
    }

    @Test
    void hidesLogicallyQuarantinedFileFromDirectAccessLookup() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of());

        new BimAssetRepository(jdbc).listFileById(7L, 41L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(MapSqlParameterSource.class), any(RowMapper.class));
        assertThat(sql.getValue())
            .contains("f.logical_quarantine_record_id IS NULL");
    }
}
