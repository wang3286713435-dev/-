package com.zhuoyu.delivery.datasteward.nas.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class FileLifecycleEpochRepositoryTest {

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
