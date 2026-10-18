package com.zhuoyu.delivery.datasteward.asset.repository;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class AssetScanTaskRepositoryTest {

    @Test
    void staleRecoveryOnlyTargetsHourlyPatrolTasks() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AssetScanTaskRepository repository = new AssetScanTaskRepository(jdbcTemplate);

        repository.recoverStaleActiveScans(Instant.parse("2026-07-24T00:00:00Z"));

        verify(jdbcTemplate).update(
            contains("root_code LIKE 'HOURLY_PATROL_%'"),
            any(MapSqlParameterSource.class)
        );
    }

    @Test
    void progressCannotRefreshARecoveredTaskLease() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AssetScanTaskRepository repository = new AssetScanTaskRepository(jdbcTemplate);

        repository.updateProgress(
            7L, 1, 10, 1, 0, 0, 0, 0, 0,
            "/isolated/patrol/file.rvt", "扫描中"
        );

        verify(jdbcTemplate).update(
            contains("AND status = 'RUNNING'"),
            any(MapSqlParameterSource.class)
        );
    }

    @Test
    void completionCannotOverwriteARecoveredTask() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AssetScanTaskRepository repository = new AssetScanTaskRepository(jdbcTemplate);

        repository.markCompleted(
            7L, 10, 8, 2, 0, 0, 0,
            "/isolated/patrol/file.rvt", null, "{}"
        );

        verify(jdbcTemplate).update(
            contains("AND status = 'RUNNING'"),
            any(MapSqlParameterSource.class)
        );
    }
}
