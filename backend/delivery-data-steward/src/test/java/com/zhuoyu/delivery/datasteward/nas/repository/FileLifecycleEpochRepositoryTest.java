package com.zhuoyu.delivery.datasteward.nas.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class FileLifecycleEpochRepositoryTest {

    @Test
    void recursiveMoveAndTrashRefuseReadOnlyNasFilesBeforeAnyDirectoryOrFileUpdate() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("SELECT f.id"),
            any(MapSqlParameterSource.class), org.mockito.ArgumentMatchers.eq(Long.class)))
            .thenReturn(List.of(41L));
        var repository = new LogicalDirectoryRepository(jdbc);

        assertThatThrownBy(() -> repository.updateDirectoryTree(5L, 7L, 2L, "docs", "archive/docs",
            "docs", "archive", 0, 3L)).isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.getCode()).isEqualTo("FILE_NOT_OBJECTIFIED"));
        assertThatThrownBy(() -> repository.markSubtreeTombstone(5L, 7L, "docs", 8L, 3L))
            .isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.getCode()).isEqualTo("FILE_NOT_OBJECTIFIED"));
        verify(jdbc, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void fileQuarantineAndRestoreAlwaysAdvanceLifecycleEpoch() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class))).thenReturn(1);
        ControlledNasRepository repository = new ControlledNasRepository(jdbc);

        repository.markObjectFileQuarantined(505L, 18497L, 31L, 42L);
        repository.restoreObjectFile(505L, 18497L, 31L, 42L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(2))
            .update(sql.capture(), any(MapSqlParameterSource.class));
        assertThat(sql.getAllValues()).allSatisfy(statement ->
            assertThat(statement).contains("file.lifecycle_epoch = file.lifecycle_epoch + 1")
        );
    }

    @Test
    void directoryQuarantineAndRestoreAdvanceEveryDescendantFileLifecycleEpoch() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class))).thenReturn(1);
        LogicalDirectoryRepository repository = new LogicalDirectoryRepository(jdbc);

        repository.markSubtreeTombstone(505L, 700L, "docs", 31L, 42L);
        repository.restoreSubtree(505L, 31L, 42L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(4))
            .update(sql.capture(), any(MapSqlParameterSource.class));
        List<String> fileUpdates = sql.getAllValues().stream()
            .filter(statement -> statement.contains("UPDATE data_file_resources file"))
            .toList();
        assertThat(fileUpdates).hasSize(2).allSatisfy(statement ->
            assertThat(statement).contains("file.lifecycle_epoch = file.lifecycle_epoch + 1")
        );
    }
}
