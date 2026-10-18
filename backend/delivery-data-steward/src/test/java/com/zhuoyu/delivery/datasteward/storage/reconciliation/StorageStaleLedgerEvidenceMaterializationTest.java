package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.support.TransactionTemplate;

class StorageStaleLedgerEvidenceMaterializationTest {

    @TempDir
    Path mappingRoot;

    @Test
    void completeScanMaterializesOpaqueHighConfidenceRetirementEvidence() throws Exception {
        Instant completedAt = Instant.parse("2026-08-11T02:00:00Z");
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        ResultSet scanGate = scanGate(completedAt);
        ResultSet staleLedger = staleLedger();
        ResultSet retiredEvidence = retiredEvidence();
        List<String> updateSql = new ArrayList<>();
        List<String> gateSql = new ArrayList<>();
        List<String> replacementSql = new ArrayList<>();
        List<String> staleLedgerSeedSql = new ArrayList<>();
        List<String> ambiguitySeedSql = new ArrayList<>();
        List<SqlParameterSource> updateParameters = new ArrayList<>();

        when(jdbcTemplate.query(
            anyString(), any(SqlParameterSource.class), any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("FROM data_asset_scan_tasks")
                && sql.contains("source_state_gate_applied")) {
                return List.of(mapper.mapRow(scanGate, 0));
            }
            if (sql.contains("FROM data_storage_reconciliation_items")) {
                return List.of();
            }
            if (sql.contains("STALE_LEDGER_RETIRED_BINDING_EVIDENCE")) {
                return List.of(mapper.mapRow(retiredEvidence, 0));
            }
            if (sql.contains("STALE_UNREFERENCED_LEDGER_SEED")) {
                staleLedgerSeedSql.add(sql);
                return List.of(mapper.mapRow(staleLedger, 0));
            }
            if (sql.contains("STALE_LEDGER_REPLACEMENT_AMBIGUITY_SEED")) {
                ambiguitySeedSql.add(sql);
                return List.of();
            }
            return List.of();
        });
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateSql.add(invocation.getArgument(0));
                updateParameters.add(invocation.getArgument(1));
                return 1;
            });
        when(jdbcTemplate.queryForObject(
            anyString(), any(SqlParameterSource.class), eq(Integer.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            gateSql.add(sql);
            return 0;
        });
        when(jdbcTemplate.queryForObject(
            anyString(), any(SqlParameterSource.class), eq(Long.class)
        )).thenAnswer(invocation -> {
            replacementSql.add(invocation.getArgument(0));
            return 0L;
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

        var result = service.recordCompletedScanEvidence(new NasScanCompletedEvent(
            31L, List.of(11L), 7L, completedAt, true, true));

        assertThat(result.staleLedgerCandidateCount()).isEqualTo(1);
        assertThat(updateSql).anyMatch(sql -> sql.contains(
            "'STALE_UNREFERENCED_LEDGER'"));
        assertThat(updateParameters).filteredOn(parameters -> parameters.hasValue("bindingId"))
            .anySatisfy(parameters -> {
            assertThat(parameters.getValue("bindingId")).isEqualTo(51L);
            assertThat(parameters.getValue("disposition"))
                .isEqualTo("AUTO_APPLY_ELIGIBLE");
            assertThat(parameters.getValue("confidence")).isEqualTo("HIGH");
        });
        assertThat(updateParameters).allSatisfy(parameters -> {
            for (String name : parameters.getParameterNames()) {
                Object value = parameters.getValue(name);
                if (value instanceof String text) {
                    assertThat(text).doesNotContain(mappingRoot.toString());
                }
            }
        });
        assertThat(gateSql).anySatisfy(sql -> assertThat(sql)
            .contains("STALE_LEDGER_ALL_MAPPINGS_DOUBLE_SCAN_GATE")
            .contains("HAVING COUNT(task.id) < 2"));
        assertThat(replacementSql).anySatisfy(sql -> assertThat(sql)
            .contains("STALE_LEDGER_PENDING_RELOCATION_COUNT")
            .contains("UNIQUE_FILE_KEY_RELOCATION_CANDIDATE")
            .contains("UNIQUE_CHECKSUM_RELOCATION_CANDIDATE"));
        assertThat(staleLedgerSeedSql).singleElement().satisfies(sql -> assertThat(sql)
            .doesNotContain("NOT EXISTS")
            .contains("LIMIT 5000"));
        assertThat(ambiguitySeedSql).singleElement().satisfies(sql -> assertThat(sql)
            .contains("COUNT(DISTINCT candidate_binding_id) > 1")
            .contains("current_file.source_state = 'SOURCE_ACTIVE'")
            .contains("source_file.source_state = 'SOURCE_MISSING_CONFIRMED'")
            .contains("ORDER BY candidates.source_binding_id, candidates.candidate_binding_id"));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("ON DUPLICATE KEY UPDATE")
            .contains("latest_scan_task_id = VALUES(latest_scan_task_id)"));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("STALE_LEDGER_SUPERSEDE_OLDER_EVIDENCE")
            .contains("governance_status = 'RESOLVED'")
            .contains("disposition = 'SUPERSEDED'")
            .contains("evidence_hash <> :evidenceHash"));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("STALE_LEDGER_SUPERSEDE_RETIRED_EVIDENCE_BACKLOG")
            .contains("governance_status = 'RESOLVED'")
            .contains("disposition = 'SUPERSEDED'")
            .contains("applied_action = 'SUPERSEDED_STALE_RETIREMENT'")
            .contains("id IN (:itemIds)"));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("STALE_LEDGER_SUPERSEDE_INAPPLICABLE_EVIDENCE")
            .contains("governance_status = 'RESOLVED'")
            .contains("latest_scan_task_id <> :scanTaskId")
            .contains("source_binding.source_state <> 'SOURCE_MISSING_CONFIRMED'"));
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

    private ResultSet staleLedger() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("file_id")).thenReturn(41L);
        when(resultSet.getLong("binding_id")).thenReturn(51L);
        when(resultSet.getLong("project_id")).thenReturn(11L);
        when(resultSet.getObject("mapping_id", Long.class)).thenReturn(21L);
        when(resultSet.getString("source_path_digest")).thenReturn("a".repeat(64));
        when(resultSet.getLong("size_bytes")).thenReturn(1234L);
        when(resultSet.getLong("source_mtime_millis")).thenReturn(5678L);
        when(resultSet.getString("quick_fingerprint")).thenReturn("b".repeat(64));
        when(resultSet.getString("checksum")).thenReturn(null);
        when(resultSet.getLong("row_version")).thenReturn(3L);
        when(resultSet.getString("source_locator"))
            .thenReturn(mappingRoot.resolve("gone.rvt").toString());
        when(resultSet.getString("mapping_root")).thenReturn(mappingRoot.toString());
        when(resultSet.getString("process_status")).thenReturn("PENDING");
        when(resultSet.getTimestamp("last_seen_at"))
            .thenReturn(Timestamp.from(Instant.parse("2026-08-10T02:00:00Z")));
        when(resultSet.getLong("active_object_version_count")).thenReturn(0L);
        when(resultSet.getLong("business_reference_count")).thenReturn(0L);
        when(resultSet.getInt("source_binding_count")).thenReturn(1);
        return resultSet;
    }

    private ResultSet retiredEvidence() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(61L);
        return resultSet;
    }
}
