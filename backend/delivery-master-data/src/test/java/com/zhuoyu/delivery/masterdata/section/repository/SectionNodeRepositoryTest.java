package com.zhuoyu.delivery.masterdata.section.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class SectionNodeRepositoryTest {

    @Test
    @SuppressWarnings("unchecked")
    void projectTreeLookupExcludesSoftDeletedRows() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                return List.of();
            });

        new SectionNodeRepository(jdbcTemplate).findByProject(503L);

        assertThat(executedSql.get())
            .contains("project_id = :projectId")
            .contains("deleted = 0");
    }

    @Test
    @SuppressWarnings("unchecked")
    void nodeLookupScopesByProjectAndExcludesSoftDeletedRows() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        AtomicReference<MapSqlParameterSource> executedParameters = new AtomicReference<>();
        when(jdbcTemplate.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                executedParameters.set(invocation.getArgument(1));
                return List.of();
            });

        assertThat(new SectionNodeRepository(jdbcTemplate).findByProjectAndId(503L, 10L)).isEmpty();

        assertThat(executedSql.get())
            .contains("project_id = :projectId")
            .contains("id = :nodeId")
            .contains("deleted = 0");
        assertThat(executedParameters.get().getValue("projectId")).isEqualTo(503L);
        assertThat(executedParameters.get().getValue("nodeId")).isEqualTo(10L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void bindingLookupLocksTheCurrentNodeRow() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                return List.of();
            });

        new SectionNodeRepository(jdbcTemplate).findByProjectAndIdForUpdate(503L, 10L);

        assertThat(executedSql.get())
            .contains("project_id = :projectId")
            .contains("deleted = 0")
            .contains("FOR UPDATE");
    }

    @Test
    void deleteLockCoversTheTargetAndItsDescendantsInStableOrder() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        AtomicReference<MapSqlParameterSource> executedParameters = new AtomicReference<>();
        when(jdbcTemplate.queryForList(anyString(), any(MapSqlParameterSource.class), eq(Long.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                executedParameters.set(invocation.getArgument(1));
                return List.of(10L, 11L);
            });

        new SectionNodeRepository(jdbcTemplate).lockSubtreeForUpdate(503L, "/1/10");

        assertThat(executedSql.get())
            .contains("project_id = :projectId")
            .contains("deleted = 0")
            .contains("path = :path")
            .contains("path LIKE :childPathPattern")
            .contains("ORDER BY id")
            .contains("FOR UPDATE");
        assertThat(executedParameters.get().getValue("childPathPattern")).isEqualTo("/1/10/%");
    }

    @Test
    void modelBindingLookupCoversTargetAndDescendantsWithinProject() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        AtomicReference<MapSqlParameterSource> executedParameters = new AtomicReference<>();
        when(jdbcTemplate.queryForObject(anyString(), any(MapSqlParameterSource.class), eq(Integer.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                executedParameters.set(invocation.getArgument(1));
                return 1;
            });

        boolean result = new SectionNodeRepository(jdbcTemplate)
            .hasModelBindingInSubtree(503L, "/1/10");

        assertThat(result).isTrue();
        assertThat(executedSql.get())
            .contains("model.project_id = :projectId")
            .contains("node.path = :path")
            .contains("node.path LIKE :childPathPattern")
            .doesNotContain("model.deleted = 0");
        assertThat(executedParameters.get().getValue("projectId")).isEqualTo(503L);
        assertThat(executedParameters.get().getValue("path")).isEqualTo("/1/10");
        assertThat(executedParameters.get().getValue("childPathPattern")).isEqualTo("/1/10/%");
    }
}
