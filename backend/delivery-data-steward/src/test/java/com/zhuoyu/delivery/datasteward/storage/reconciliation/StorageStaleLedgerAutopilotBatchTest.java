package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class StorageStaleLedgerAutopilotBatchTest {

    @Test
    void failsClosedWhenAutomaticGovernanceHasNoProjectAllowlist() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        StorageHighConfidenceSourceGovernanceApplicationService service = service(
            jdbcTemplate, mock(TransactionTemplate.class), "");

        assertThat(service.applyEligibleAutopilotBatch()).isZero();
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void ignoresCompletedScansOutsideTheProjectAllowlist() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        StorageHighConfidenceSourceGovernanceApplicationService service = service(
            jdbcTemplate, mock(TransactionTemplate.class), "503");

        int applied = service.applyCompletedScanHighConfidence(
            new NasScanCompletedEvent(
                31L, List.of(518L), 9L, Instant.now(), true, true));

        assertThat(applied).isZero();
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void dispatchesStaleLedgerEvidenceToItsDedicatedBoundedAction() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
        AtomicBoolean projectFenceObserved = new AtomicBoolean(false);
        ResultSet item = mock(ResultSet.class);
        when(item.getLong("id")).thenReturn(41L);
        when(item.getLong("row_version")).thenReturn(7L);
        when(item.getString("evidence_kind"))
            .thenReturn("STALE_UNREFERENCED_LEDGER");
        when(jdbcTemplate.query(
            anyString(), any(SqlParameterSource.class), any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("FROM data_objectification_autopilot")) {
                ResultSet operator = mock(ResultSet.class);
                when(operator.getLong("operator_user_id")).thenReturn(9L);
                return List.of(mapper.mapRow(operator, 0));
            }
            if (sql.contains("FROM data_file_source_governance_items")) {
                SqlParameterSource parameters = invocation.getArgument(1);
                assertThat(sql).contains("project_id IN (:projectIds)");
                assertThat(parameters.getValue("projectIds"))
                    .isEqualTo(Set.of(503L));
                projectFenceObserved.set(true);
                return List.of(mapper.mapRow(item, 0));
            }
            return List.of();
        });
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(null);
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
        StorageHighConfidenceSourceGovernanceApplicationService service = spy(
            new StorageHighConfidenceSourceGovernanceApplicationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                new ObjectMapper(),
                transactionTemplate,
                mock(BimAssetRepository.class),
                mock(AssetScanCandidateRepository.class),
                mock(DynamicNasSourceBindingService.class),
                mock(NasSourceStateRepository.class),
                true,
                1024L,
                2048L,
                1024L,
                2048L,
                "503"));
        doReturn(new StorageHighConfidenceSourceGovernanceApplicationService.AppliedAction(
            41L, 11L, "AUTO_RETIRE_STALE_LEDGER", 81L))
            .when(service).applyStaleLedgerRetirement(
                41L, 7L, 9L, "Autopilot 高置信治理小批应用");
        doReturn(new StorageHighConfidenceSourceGovernanceApplicationService.AppliedAction(
            41L, 11L, "CONFIRM_RELOCATION", 81L))
            .when(service).applyRelocation(
                41L, 7L, null, 9L, "Autopilot 高置信治理小批应用", true);

        int applied = service.applyEligibleAutopilotBatch();

        assertThat(applied).isEqualTo(1);
        assertThat(projectFenceObserved).isTrue();
        verify(service).applyStaleLedgerRetirement(
            41L, 7L, 9L, "Autopilot 高置信治理小批应用");
        verify(service, never()).applyRelocation(
            41L, 7L, null, 9L, "Autopilot 高置信治理小批应用", true);
    }

    private StorageHighConfidenceSourceGovernanceApplicationService service(
        NamedParameterJdbcTemplate jdbcTemplate,
        TransactionTemplate transactionTemplate,
        String projectAllowlist
    ) {
        return new StorageHighConfidenceSourceGovernanceApplicationService(
            jdbcTemplate,
            mock(AuditLogApplicationService.class),
            new ObjectMapper(),
            transactionTemplate,
            mock(BimAssetRepository.class),
            mock(AssetScanCandidateRepository.class),
            mock(DynamicNasSourceBindingService.class),
            mock(NasSourceStateRepository.class),
            true,
            1024L,
            2048L,
            1024L,
            2048L,
            projectAllowlist);
    }
}
