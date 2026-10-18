package com.zhuoyu.delivery.datasteward.nas.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class ControlledNasRepositoryObjectLockTest {

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void locksTheFileAndItsActiveObjectVersionForCanonicalModelAdoption() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            any(String.class),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        ControlledNasRepository repository = new ControlledNasRepository(jdbc);

        assertThat(repository.findFileForUpdate(505L, 18497L)).isEmpty();

        assertThat(sqlSeen).singleElement().satisfies(sql -> assertThat(sql)
            .contains("file.project_id = :projectId")
            .contains("file.id = :fileId")
            .contains("version.active = 1")
            .contains("version.storage_state = 'OBJECT_STORED'")
            .contains("LIMIT 1")
            .contains("FOR UPDATE"));
    }
}
