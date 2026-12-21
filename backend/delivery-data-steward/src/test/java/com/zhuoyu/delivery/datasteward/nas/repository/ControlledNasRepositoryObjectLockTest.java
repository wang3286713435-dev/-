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

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void findActiveFileByDirectoryAndNameExcludesQuarantinedAndDeletedTokenRows() {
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

        assertThat(repository.findActiveFileByDirectoryAndName(844L, 12662860L, "S(6).ifc")).isEmpty();

        assertThat(sqlSeen).singleElement().satisfies(sql -> assertThat(sql)
            .contains("deleted = 0")
            .contains("delete_token = 0")
            .contains("logical_quarantine_record_id IS NULL")
            .contains("process_status <> 'QUARANTINED'"));
    }

    @Test
    void quarantineAndRestoreToggleDeleteTokenToReleaseUniqueNameKey() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> updates = new ArrayList<>();
        when(jdbc.update(any(String.class), any(MapSqlParameterSource.class))).thenAnswer(invocation -> {
            updates.add(invocation.getArgument(0));
            return 1;
        });
        ControlledNasRepository repository = new ControlledNasRepository(jdbc);

        repository.markObjectFileQuarantined(844L, 149875L, 105L, 1L);
        repository.restoreObjectFile(844L, 149875L, 105L, 1L);

        assertThat(updates).hasSize(2);
        assertThat(updates.get(0))
            .contains("file.process_status = 'QUARANTINED'")
            .contains("file.delete_token = file.id");
        assertThat(updates.get(1))
            .contains("file.process_status = 'PROCESSED'")
            .contains("file.delete_token = 0");
    }
}
