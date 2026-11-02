package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyFenceTestDatabase;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.support.KeyHolder;

class StorageStaleLedgerRetirementApplicationServiceTest {

    @TempDir
    Path mappingRoot;

    private NasLegacyFenceTestDatabase database;

    @BeforeEach void database() { database = new NasLegacyFenceTestDatabase(11); }
    @AfterEach void closeDatabase() { database.close(); }

    @Test
    void retiresOnlyLedgerRowsWithoutTouchingNasOrObjectBytes() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        List<String> updateSql = new ArrayList<>();
        List<String> querySql = new ArrayList<>();
        List<SqlParameterSource> updateParameters = new ArrayList<>();
        stubFenceReads(jdbcTemplate, querySql);

        when(jdbcTemplate.query(
            anyString(), any(SqlParameterSource.class), any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("FROM data_file_source_governance_items")
                && sql.contains("FOR UPDATE")) {
                return List.of(mapper.mapRow(governanceItem(), 0));
            }
            if (sql.contains("FROM data_file_source_bindings binding")
                && sql.contains("FOR UPDATE")) {
                return List.of(mapper.mapRow(sourceBinding(), 0));
            }
            return List.of();
        });
        when(jdbcTemplate.queryForObject(
            anyString(), any(SqlParameterSource.class), eq(Integer.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            querySql.add(sql);
            if (sql.contains("STALE_LEDGER_CURRENT_SCAN_GATE")) {
                return 1;
            }
            if (sql.contains("STALE_LEDGER_ALL_MAPPINGS_DOUBLE_SCAN_GATE")) {
                return 0;
            }
            if (sql.contains("FROM data_file_source_bindings")) {
                return 1;
            }
            return 0;
        });
        when(jdbcTemplate.queryForObject(
            anyString(), any(SqlParameterSource.class), eq(Long.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            querySql.add(sql);
            if (sql.stripLeading().startsWith("SELECT COUNT(1)")
                && sql.contains("FROM data_file_object_versions")) {
                return 1L;
            }
            return 0L;
        });
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateSql.add(invocation.getArgument(0));
                updateParameters.add(invocation.getArgument(1));
                return 1;
            });
        when(jdbcTemplate.update(
            anyString(), any(SqlParameterSource.class), any(KeyHolder.class)
        )).thenAnswer(invocation -> {
            KeyHolder keyHolder = invocation.getArgument(2);
            keyHolder.getKeyList().add(Map.of("id", 81L));
            return 1;
        });
        StorageHighConfidenceSourceGovernanceApplicationService service =
            new StorageHighConfidenceSourceGovernanceApplicationService(
                jdbcTemplate,
                audit,
                new ObjectMapper(),
                database.transaction,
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

        var result = database.transaction.execute(ignored -> service.applyStaleLedgerRetirement(
            41L, 7L, 9L, "自动闭环历史空台账"));

        assertThat(result.action()).isEqualTo("AUTO_RETIRE_STALE_LEDGER");
        var order = inOrder(jdbcTemplate);
        order.verify(jdbcTemplate).queryForList(
            eq("SELECT project_id FROM data_file_source_governance_items WHERE id=:itemId AND deleted=0"),
            eq(Map.of("itemId", 41L)), eq(Long.class));
        order.verify(jdbcTemplate).queryForList(eq("SELECT id FROM core_projects WHERE id=:project FOR UPDATE"),
            eq(Map.of("project", 11L)), eq(Long.class));
        order.verify(jdbcTemplate).queryForList(
            eq("SELECT run_handle FROM data_nas_initialization_runs WHERE active_project_id=:project FOR SHARE"),
            eq(Map.of("project", 11L)), eq(String.class));
        order.verify(jdbcTemplate).query(org.mockito.ArgumentMatchers.argThat(sql ->
            sql.contains("FROM data_file_source_governance_items") && sql.contains("FOR UPDATE")),
            any(SqlParameterSource.class), any(RowMapper.class));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("UPDATE data_file_source_bindings")
            .contains("source_state = 'SOURCE_RETIRED'")
            .contains("content_state = 'SOURCE_BLOCKED'"));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("UPDATE data_file_resources")
            .contains("source_state = 'SOURCE_RETIRED'")
            .contains("deleted = 1")
            .doesNotContain("NOT EXISTS")
            .doesNotContain("UPDATE data_storage_objects")
            .doesNotContain("UPDATE data_file_object_versions"));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("UPDATE data_file_access_tickets")
            .contains("status = 'REVOKED'")
            .contains("status = 'ACTIVE'"));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("UPDATE visualization_artifact_tickets")
            .contains("status = 'REVOKED'")
            .contains("status = 'ACTIVE'"));
        assertThat(updateSql).anySatisfy(sql -> assertThat(sql)
            .contains("STALE_LEDGER_SUPERSEDE_RETIRED_BINDING_EVIDENCE")
            .contains("governance_status = 'RESOLVED'")
            .contains("disposition = 'SUPERSEDED'")
            .contains("applied_action = 'SUPERSEDED_STALE_RETIREMENT'")
            .contains("governance.id <> :itemId")
            .contains("governance.binding_id = :bindingId")
            .contains("JSON_CONTAINS"));
        assertThat(querySql).anySatisfy(sql -> assertThat(sql)
            .contains("visualization_model_shares")
            .contains("status = 'ACTIVE'"));
        assertThat(querySql).anySatisfy(sql -> assertThat(sql)
            .contains("STALE_LEDGER_ALL_MAPPINGS_DOUBLE_SCAN_GATE")
            .contains("data_asset_project_path_mappings")
            .contains("HAVING COUNT(task.id) < 2"));
        assertThat(updateParameters).allSatisfy(parameters -> {
            for (String name : parameters.getParameterNames()) {
                Object value = parameters.getValue(name);
                if (value instanceof String text) {
                    assertThat(text).doesNotContain(mappingRoot.toString());
                }
            }
        });
        verify(audit).record(
            eq(11L),
            eq("data-steward"),
            eq("storage.file-source-governance.stale-ledger.auto-retire"),
            eq("FILE_SOURCE_GOVERNANCE_ITEM"),
            anyString(),
            eq(9L),
            any());
    }

    @Test void pausedIntakeRejectsRetirementBeforeAnyItemLockOrWrite() {
        var jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        var audit = mock(AuditLogApplicationService.class);
        stubFenceReads(jdbcTemplate, new ArrayList<>());
        database.jdbc.getJdbcTemplate().update(
            "INSERT INTO data_nas_initialization_runs(run_handle,project_id,status) VALUES ('owned',11,'PAUSED')");
        var service = new StorageHighConfidenceSourceGovernanceApplicationService(jdbcTemplate, audit,
            new ObjectMapper(), database.transaction, mock(BimAssetRepository.class), mock(AssetScanCandidateRepository.class),
            mock(DynamicNasSourceBindingService.class), mock(NasSourceStateRepository.class), false,
            1024L, 2048L, 1024L, 2048L, "");

        assertThatThrownBy(() -> database.transaction.execute(ignored ->
            service.applyStaleLedgerRetirement(41L, 7L, 9L, "isolated ownership rejection")))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        verify(jdbcTemplate, never()).query(anyString(), any(SqlParameterSource.class), any(RowMapper.class));
        verify(jdbcTemplate, never()).update(anyString(), any(SqlParameterSource.class));
        verify(jdbcTemplate, never()).update(anyString(), any(SqlParameterSource.class), any(KeyHolder.class));
        verifyNoInteractions(audit);
    }

    private void stubFenceReads(NamedParameterJdbcTemplate jdbcTemplate, List<String> queries) {
        when(jdbcTemplate.queryForList(anyString(), anyMap(), eq(Long.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Map<String, ?> parameters = invocation.getArgument(1);
            queries.add(sql);
            if (sql.startsWith("SELECT project_id FROM data_file_source_governance_items")) return List.of(11L);
            return database.jdbc.queryForList(sql, parameters, Long.class);
        });
        when(jdbcTemplate.queryForList(anyString(), anyMap(), eq(String.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Map<String, ?> parameters = invocation.getArgument(1);
            queries.add(sql);
            return database.jdbc.queryForList(sql, parameters, String.class);
        });
    }

    private ResultSet governanceItem() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(41L);
        when(resultSet.getLong("project_id")).thenReturn(11L);
        when(resultSet.getObject("mapping_id", Long.class)).thenReturn(21L);
        when(resultSet.getObject("binding_id", Long.class)).thenReturn(51L);
        when(resultSet.getString("observed_path_digest")).thenReturn("a".repeat(64));
        when(resultSet.getString("candidate_identity_hash")).thenReturn("b".repeat(64));
        when(resultSet.getString("evidence_kind"))
            .thenReturn("STALE_UNREFERENCED_LEDGER");
        when(resultSet.getString("candidate_binding_ids_json")).thenReturn("[]");
        when(resultSet.getLong("observed_size_bytes")).thenReturn(1234L);
        when(resultSet.getLong("observed_mtime_millis")).thenReturn(5678L);
        when(resultSet.getString("governance_status")).thenReturn("PENDING");
        when(resultSet.getString("evidence_hash")).thenReturn("c".repeat(64));
        when(resultSet.getString("rule_version")).thenReturn("M3Y5A2-D1-R1");
        when(resultSet.getString("aggregation_key")).thenReturn("d".repeat(64));
        when(resultSet.getString("disposition")).thenReturn("AUTO_APPLY_ELIGIBLE");
        when(resultSet.getString("confidence")).thenReturn("HIGH");
        when(resultSet.getInt("stable_observation_count")).thenReturn(1);
        when(resultSet.getObject("latest_scan_task_id", Long.class)).thenReturn(31L);
        when(resultSet.getLong("row_version")).thenReturn(7L);
        return resultSet;
    }

    private ResultSet sourceBinding() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(51L);
        when(resultSet.getLong("file_id")).thenReturn(151L);
        when(resultSet.getString("asset_uuid"))
            .thenReturn("00000000-0000-0000-0000-000000000151");
        when(resultSet.getLong("project_id")).thenReturn(11L);
        when(resultSet.getObject("mapping_id", Long.class)).thenReturn(21L);
        when(resultSet.getString("source_locator"))
            .thenReturn(mappingRoot.resolve("missing.rvt").toString());
        when(resultSet.getString("source_path_digest")).thenReturn("a".repeat(64));
        when(resultSet.getLong("size_bytes")).thenReturn(1234L);
        when(resultSet.getLong("source_mtime_millis")).thenReturn(5678L);
        when(resultSet.getString("source_state"))
            .thenReturn("SOURCE_MISSING_CONFIRMED");
        when(resultSet.getLong("row_version")).thenReturn(3L);
        when(resultSet.getString("process_status")).thenReturn("PENDING");
        when(resultSet.getString("mapping_root")).thenReturn(mappingRoot.toString());
        return resultSet;
    }
}
