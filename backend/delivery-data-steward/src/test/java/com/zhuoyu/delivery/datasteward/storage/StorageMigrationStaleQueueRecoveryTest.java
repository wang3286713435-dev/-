package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class StorageMigrationStaleQueueRecoveryTest {

    private NamedParameterJdbcTemplate jdbcTemplate;
    private StorageMigrationApplicationService service;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        service = new StorageMigrationApplicationService(
            jdbcTemplate,
            mock(AssetApplicationService.class),
            mock(StorageService.class),
            mock(AuditLogApplicationService.class),
            mock(PlatformTransactionManager.class),
            mock(SystemRoleApplicationService.class),
            mock(ObjectifiedFileRevisionProjector.class)
        );
        when(jdbcTemplate.update(any(String.class), any(MapSqlParameterSource.class))).thenReturn(1);
        var fence = mock(com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence.class);
        when(fence.legacyAdmissionAllowed(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        ReflectionTestUtils.setField(service, "executionFence", fence);
        when(jdbcTemplate.queryForList(any(String.class), any(java.util.Map.class), org.mockito.ArgumentMatchers.eq(Long.class)))
            .thenReturn(List.of(11L));
    }

    @Test
    void staleItemRecoveryUsesItemHeartbeatWithoutMutatingCurrentJobLease() {
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);

        ReflectionTestUtils.invokeMethod(service, "recoverStaleQueueItems");

        org.mockito.Mockito.verify(jdbcTemplate, org.mockito.Mockito.atLeastOnce())
            .update(sqlCaptor.capture(), any(MapSqlParameterSource.class));
        String itemRecoverySql = sqlCaptor.getAllValues().stream()
            .filter(sql -> sql.contains("WORKER_RECOVERED"))
            .findFirst()
            .orElseThrow();

        assertThat(itemRecoverySql)
            .contains("i.item_status = 'RUNNING'")
            .contains("i.last_heartbeat_at < TIMESTAMPADD")
            .doesNotContain("j.worker_lease_until = NULL")
            .doesNotContain("j.worker_lease_owner = NULL")
            .doesNotContain("j.worker_lease_until < CURRENT_TIMESTAMP");
    }

    @Test
    void expiredJobLeaseRecoveryWaitsUntilNoRunningItemRemains() {
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);

        ReflectionTestUtils.invokeMethod(service, "recoverExpiredQueueJobLeases");

        org.mockito.Mockito.verify(jdbcTemplate, org.mockito.Mockito.atLeastOnce())
            .update(sqlCaptor.capture(), any(MapSqlParameterSource.class));
        String leaseRecoverySql = sqlCaptor.getAllValues().stream()
            .filter(sql -> sql.contains("worker_lease_owner = NULL"))
            .findFirst()
            .orElseThrow();

        assertThat(leaseRecoverySql)
            .contains("worker_lease_until < CURRENT_TIMESTAMP")
            .contains("NOT EXISTS")
            .contains("running_item.item_status = 'RUNNING'");
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void currentJobWithFreshRunningItemCannotBeLeasedBySecondWorker() {
        List<String> queries = new ArrayList<>();
        when(jdbcTemplate.query(
            any(String.class),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            queries.add(invocation.getArgument(0));
            return List.of();
        });

        ReflectionTestUtils.invokeMethod(service, "leaseNextQueueJob", "worker-two");

        assertThat(queries).singleElement().satisfies(sql -> assertThat(sql)
            .contains("NOT EXISTS")
            .contains("running_item.item_status = 'RUNNING'"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void leaseClaimRechecksThatNoRunningItemAppearedAfterSelection() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(923L);
        when(resultSet.getString("job_code")).thenReturn("M3Y-TEST");
        when(resultSet.getString("job_name")).thenReturn("stale recovery");
        when(resultSet.getString("job_status")).thenReturn("RUNNING");
        when(resultSet.getString("target_provider")).thenReturn("MINIO");
        when(resultSet.getInt("max_files_per_tick")).thenReturn(2);
        when(resultSet.getLong("max_bytes_per_tick")).thenReturn(1024L);
        when(resultSet.getLong("max_file_size_bytes")).thenReturn(1024L);
        when(resultSet.getBoolean("continue_on_failure")).thenReturn(true);
        when(resultSet.getLong("created_by")).thenReturn(1L);
        when(jdbcTemplate.query(
            any(String.class),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(resultSet, 0));
        });
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);

        ReflectionTestUtils.invokeMethod(service, "leaseNextQueueJob", "worker-two");

        org.mockito.Mockito.verify(jdbcTemplate, org.mockito.Mockito.atLeastOnce())
            .update(sqlCaptor.capture(), any(MapSqlParameterSource.class));
        String leaseClaimSql = sqlCaptor.getAllValues().stream()
            .filter(sql -> sql.contains("worker_lease_until = :leaseUntil"))
            .findFirst()
            .orElseThrow();
        assertThat(leaseClaimSql)
            .contains("NOT EXISTS")
            .contains("running_item.item_status = 'RUNNING'");
    }
}
