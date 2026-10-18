package com.zhuoyu.delivery.datasteward.nas.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.dao.EmptyResultDataAccessException;

import com.zhuoyu.delivery.shared.exception.BusinessException;

class LogicalDirectoryRepositoryLockOrderTest {

    @Test
    void acceptsTheProjectedLegacyRootAsAnObjectUploadMountPoint() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(any(String.class), any(SqlParameterSource.class), eq(Long.class)))
            .thenReturn(343L);
        LogicalDirectoryRepository repository = new LogicalDirectoryRepository(jdbc);

        assertThat(repository.requireRootDirectoryId(503L)).isEqualTo(343L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        assertThat(sql.getValue())
            .contains("directory.directory_mode IN ('LOGICAL_OBJECT', 'LEGACY_NAS')");
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void acceptsAnOpaqueProjectedLegacyDirectoryAsAnObjectUploadMountPoint() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(any(String.class), any(SqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of(901L));
        LogicalDirectoryRepository repository = new LogicalDirectoryRepository(jdbc);

        assertThat(repository.requireUploadDirectoryId(503L, "ldh_" + "a".repeat(64))).isEqualTo(901L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(SqlParameterSource.class), any(RowMapper.class));
        assertThat(sql.getValue())
            .contains("directory.directory_mode IN ('LOGICAL_OBJECT', 'LEGACY_NAS')");
    }

    @Test
    void closesRootUploadTargetResolutionWhenTheProjectHasNoLogicalWorkspace() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(any(String.class), any(SqlParameterSource.class), eq(Long.class)))
            .thenThrow(new EmptyResultDataAccessException(1));
        LogicalDirectoryRepository repository = new LogicalDirectoryRepository(jdbc);

        assertThatThrownBy(() -> repository.requireRootDirectoryId(503L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("UPLOAD_TARGET_DIRECTORY_INVALID")
            );
    }

    @Test
    void locksDirectoryThenFileRangesBeforeTheCallerLocksWorkspace() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        LogicalDirectoryRepository repository = new LogicalDirectoryRepository(jdbc);

        repository.lockCutoverSourceRows(503L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).queryForList(
            sql.capture(),
            any(SqlParameterSource.class),
            eq(Long.class)
        );
        List<String> statements = sql.getAllValues();
        assertThat(statements.get(0))
            .contains("FROM data_nas_directory_records")
            .contains("WHERE project_id = :projectId")
            .contains("ORDER BY id ASC")
            .contains("FOR UPDATE");
        assertThat(statements.get(1))
            .contains("FROM data_file_resources")
            .contains("WHERE project_id = :projectId")
            .contains("ORDER BY id ASC")
            .contains("FOR UPDATE");
    }
}
