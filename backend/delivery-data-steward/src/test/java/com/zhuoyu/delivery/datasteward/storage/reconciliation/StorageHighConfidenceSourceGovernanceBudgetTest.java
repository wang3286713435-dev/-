package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.support.TransactionTemplate;

class StorageHighConfidenceSourceGovernanceBudgetTest {

    @Test
    void overBudgetCandidateStaysWaitingWithoutReadingWholeFile() throws Exception {
        long oversized = 8L * 1024L * 1024L * 1024L;
        Instant completedAt = Instant.parse("2026-07-25T02:00:00Z");
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        ResultSet scanGate = scanGate(completedAt);
        ResultSet hashSeed = hashSeed(oversized);
        ResultSet evidenceSeed = evidenceSeed(oversized);

        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("FROM data_asset_scan_tasks")) {
                return List.of(mapper.mapRow(scanGate, 0));
            }
            if (sql.contains("FROM data_storage_reconciliation_items")) {
                return List.of();
            }
            if (sql.contains("mapping.nas_path AS mapping_root")
                && sql.contains("governance.row_version")) {
                return List.of(mapper.mapRow(hashSeed, 0));
            }
            if (sql.contains("source_binding.file_id AS source_file_id")) {
                return List.of(mapper.mapRow(evidenceSeed, 0));
            }
            return List.of();
        });
        List<String> updateSql = new ArrayList<>();
        List<SqlParameterSource> updateParameters = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateSql.add(invocation.getArgument(0));
                updateParameters.add(invocation.getArgument(1));
                return 1;
            });
        StorageHighConfidenceSourceGovernanceApplicationService service =
            new StorageHighConfidenceSourceGovernanceApplicationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                new ObjectMapper(),
                mock(TransactionTemplate.class),
                mock(BimAssetRepository.class),
                mock(AssetScanCandidateRepository.class),
                mock(DynamicNasSourceBindingService.class),
                mock(NasSourceStateRepository.class),
                false,
                1024L,
                2048L,
                1024L,
                2048L,
                "");

        var result = assertTimeoutPreemptively(
            Duration.ofSeconds(1),
            () -> service.recordCompletedScanEvidence(new NasScanCompletedEvent(
                31L, List.of(11L), 7L, completedAt, true, true)));

        assertThat(result.capturedObservationCount()).isZero();
        assertThat(updateSql)
            .anyMatch(sql -> sql.contains("disposition = :disposition"))
            .noneMatch(sql -> sql.contains("SET observed_checksum = :checksum"));
        assertThat(updateParameters)
            .filteredOn(parameters -> parameters.hasValue("disposition"))
            .anySatisfy(parameters ->
                assertThat(parameters.getValue("disposition"))
                    .isEqualTo("WAIT_FULL_CHECKSUM"));
    }

    private ResultSet scanGate(Instant completedAt) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(31L);
        when(resultSet.getLong("project_id")).thenReturn(11L);
        when(resultSet.getTimestamp("completed_at"))
            .thenReturn(Timestamp.from(completedAt));
        when(resultSet.getString("source_state_gate_applied")).thenReturn("true");
        return resultSet;
    }

    private ResultSet hashSeed(long sizeBytes) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(41L);
        when(resultSet.getLong("project_id")).thenReturn(11L);
        when(resultSet.getObject("mapping_id", Long.class)).thenReturn(21L);
        when(resultSet.getString("observed_path_digest")).thenReturn("a".repeat(64));
        when(resultSet.getLong("observed_size_bytes")).thenReturn(sizeBytes);
        when(resultSet.getLong("observed_mtime_millis")).thenReturn(1234L);
        when(resultSet.getString("evidence_kind"))
            .thenReturn("CHECKSUM_RELOCATION_HASH_PENDING");
        when(resultSet.getString("candidate_binding_ids_json")).thenReturn("[51]");
        when(resultSet.getLong("row_version")).thenReturn(3L);
        when(resultSet.getString("mapping_root")).thenReturn("/not/read");
        when(resultSet.getString("raw_path")).thenReturn("/not/read/large.rvt");
        return resultSet;
    }

    private ResultSet evidenceSeed(long sizeBytes) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(41L);
        when(resultSet.getLong("project_id")).thenReturn(11L);
        when(resultSet.getObject("mapping_id", Long.class)).thenReturn(21L);
        when(resultSet.getString("candidate_identity_hash")).thenReturn("b".repeat(64));
        when(resultSet.getString("evidence_kind"))
            .thenReturn("CHECKSUM_RELOCATION_HASH_PENDING");
        when(resultSet.getString("observed_path_digest")).thenReturn("a".repeat(64));
        when(resultSet.getLong("observed_size_bytes")).thenReturn(sizeBytes);
        when(resultSet.getLong("observed_mtime_millis")).thenReturn(1234L);
        when(resultSet.getString("observed_checksum")).thenReturn(null);
        when(resultSet.getString("candidate_binding_ids_json")).thenReturn("[51]");
        when(resultSet.getInt("candidate_count")).thenReturn(1);
        when(resultSet.getLong("scan_candidate_id")).thenReturn(61L);
        return resultSet;
    }
}
