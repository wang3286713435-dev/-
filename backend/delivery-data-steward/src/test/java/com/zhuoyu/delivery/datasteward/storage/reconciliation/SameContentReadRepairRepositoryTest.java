package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class SameContentReadRepairRepositoryTest {

    @Test
    void exactGraphQueryPinsProjectFileAndReplacementBeforeTakingAnyWrite() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(List.of(Map.of("file_id", 100L, "revision_id", 41L)));
        var repository = new SameContentReadRepairRepository(jdbc);

        var result = repository.snapshot(505L, 100L, 701L, true);

        var sql = ArgumentCaptor.forClass(String.class);
        var params = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).queryForList(sql.capture(), params.capture());
        assertThat(sql.getValue()).contains("f.project_id=:projectId", "f.id=:fileId", "target.id=:targetId", "FOR UPDATE",
            "f.logical_quarantine_record_id IS NULL");
        assertThat(params.getValue().getValue("projectId")).isEqualTo(505L);
        assertThat(params.getValue().getValue("targetId")).isEqualTo(701L);
        assertThat(result).containsEntry("file_id", "100").containsEntry("revision_id", "41");
    }
}
