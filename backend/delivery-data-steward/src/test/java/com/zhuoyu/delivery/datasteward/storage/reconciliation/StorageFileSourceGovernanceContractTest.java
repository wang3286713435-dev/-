package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceCandidateResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupDetailResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupResolveRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceRecoveryRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class StorageFileSourceGovernanceContractTest {

    @Test
    @SuppressWarnings("unchecked")
    void manualTargetUsesLargestProjectsActiveGroupCount() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("FROM core_users") ? List.of(true) : List.of();
        });
        List<String> countSql = new ArrayList<>();
        when(jdbcTemplate.queryForObject(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Long.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            countSql.add(sql);
            if (sql.contains("MAX(project_groups.group_count)")) {
                return 101L;
            }
            if (sql.contains("FROM (")) {
                return 101L;
            }
            return 3900L;
        });
        StorageFileSourceGovernanceApplicationService service =
            new StorageFileSourceGovernanceApplicationService(
                jdbcTemplate,
                mock(StorageHighConfidenceSourceGovernanceApplicationService.class),
                mock(NotificationApplicationService.class),
                mock(AuditLogApplicationService.class),
                new ObjectMapper());

        var response = service.list(1L, null, null, null, 1, 20);

        assertThat(response.totalGroups()).isEqualTo(101);
        assertThat(response.affectedFileCount()).isEqualTo(3900);
        assertThat(response.manualGroupTarget()).isEqualTo(100);
        assertThat(response.overTarget()).isTrue();
        assertThat(countSql).anySatisfy(sql -> assertThat(sql)
            .contains("GROUP BY grouped.project_id")
            .contains("governance.governance_status IN (")
            .contains("'PENDING', 'DEFERRED', 'WAITING_RESCAN'"));
    }

    @Test
    void detailIsFlatAndIncludesCandidatesAndMembers() throws Exception {
        GovernanceGroupDetailResponse response = new GovernanceGroupDetailResponse(
            "a".repeat(64),
            11L,
            "P-11",
            "Project 11",
            "AMBIGUOUS_CHECKSUM",
            "GOVERNANCE_REQUIRED",
            "MEDIUM",
            "model.rvt",
            3,
            2,
            "需要确认。",
            "请选择候选。",
            "PENDING",
            Instant.parse("2026-07-25T01:00:00Z"),
            7L,
            List.of("CONFIRM_RELOCATION", "DEFER"),
            List.of(new GovernanceCandidateResponse(
                "b".repeat(64), "candidate.rvt", 12L, "PENDING")),
            List.of());

        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        var json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        assertThat(json.has("group")).isFalse();
        assertThat(json.path("groupId").asText()).isEqualTo("a".repeat(64));
        assertThat(json.path("candidates").isArray()).isTrue();
        assertThat(json.path("members").isArray()).isTrue();
        assertThat(json.path("allowedActions").get(0).asText())
            .isEqualTo("CONFIRM_RELOCATION");
    }

    @Test
    void numericGroupIdsAreRejectedBeforeAnyDatabaseLookup() {
        StorageFileSourceGovernanceApplicationService service = service();

        assertThatThrownBy(() -> service.get(1L, "123"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_SOURCE_GOVERNANCE_GROUP_ID_INVALID");
    }

    @Test
    void resolveRequiresExplicitConfirmationAndRowVersion() {
        StorageFileSourceGovernanceApplicationService service = service();

        assertThatThrownBy(() -> service.resolve(
            1L,
            "a".repeat(64),
            new GovernanceGroupResolveRequest("DEFER", null, false, 1L, null)))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_SOURCE_GOVERNANCE_CONFIRMATION_REQUIRED");
        assertThatThrownBy(() -> service.resolve(
            1L,
            "a".repeat(64),
            new GovernanceGroupResolveRequest("DEFER", null, true, null, null)))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_SOURCE_GOVERNANCE_RESOLVE_REQUEST_INVALID");
        assertThatThrownBy(() -> service.resolve(
            1L,
            "a".repeat(64),
            new GovernanceGroupResolveRequest("DEFER", "123", true, 1L, null)))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_SOURCE_GOVERNANCE_CANDIDATE_INVALID");
    }

    @Test
    @SuppressWarnings("unchecked")
    void staleLedgerRecoveryRequiresConfirmationAndUsesOpaqueExecutionIdentity() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("FROM core_users") ? List.of(true) : List.of();
        });
        when(jdbcTemplate.queryForObject(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Long.class)
        )).thenReturn(11L);
        StorageHighConfidenceSourceGovernanceApplicationService highConfidence =
            mock(StorageHighConfidenceSourceGovernanceApplicationService.class);
        when(highConfidence.restoreStaleLedgerRetirement(51L, 3L, 7L, "restore"))
            .thenReturn(new StorageHighConfidenceSourceGovernanceApplicationService.AppliedAction(
                31L, 11L, "RESTORE_STALE_LEDGER", 51L));
        StorageFileSourceGovernanceApplicationService service =
            new StorageFileSourceGovernanceApplicationService(
                jdbcTemplate,
                highConfidence,
                mock(NotificationApplicationService.class),
                mock(AuditLogApplicationService.class),
                new ObjectMapper());

        assertThatThrownBy(() -> service.restoreStaleLedgerRetirement(
            7L, 51L, new GovernanceRecoveryRequest(false, 3L, "restore")))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_SOURCE_GOVERNANCE_CONFIRMATION_REQUIRED");

        var restored = service.restoreStaleLedgerRetirement(
            7L, 51L, new GovernanceRecoveryRequest(true, 3L, "restore"));

        assertThat(restored.executionId()).isEqualTo(51L);
        assertThat(restored.projectId()).isEqualTo(11L);
        assertThat(restored.action()).isEqualTo("RESTORE_STALE_LEDGER");
        assertThat(restored.status()).isEqualTo("ROLLED_BACK");
        verify(highConfidence).restoreStaleLedgerRetirement(51L, 3L, 7L, "restore");
    }

    @Test
    void relocationActionOnlyAppearsWhenFullEvidenceAndCandidatesAgree() {
        StorageFileSourceGovernanceApplicationService service = service();

        assertThat(service.allowedActions(
            "AMBIGUOUS_CHECKSUM",
            "MANUAL_APPLY_ELIGIBLE",
            "PENDING",
            "HIGH",
            2,
            true)).contains("CONFIRM_RELOCATION", "MARK_INDEPENDENT_COPY");
        assertThat(service.allowedActions(
            "AMBIGUOUS_CHECKSUM",
            "GOVERNANCE_REQUIRED",
            "PENDING",
            "MEDIUM",
            2,
            true)).doesNotContain("CONFIRM_RELOCATION", "MARK_INDEPENDENT_COPY");
        assertThat(service.allowedActions(
            "AMBIGUOUS_CHECKSUM",
            "WAIT_FULL_CHECKSUM",
            "PENDING",
            "UNVERIFIED",
            2,
            false)).doesNotContain("CONFIRM_RELOCATION", "MARK_INDEPENDENT_COPY");
        assertThat(service.allowedActions(
            "OBJECTIFICATION_SOURCE_UNREADABLE",
            "GOVERNANCE_REQUIRED",
            "PENDING",
            "UNVERIFIED",
            0,
            false)).containsExactly(
                "REQUEST_RESCAN", "DEFER");
        assertThat(service.allowedActions(
            "OBJECTIFICATION_RETRY_EXHAUSTED",
            "GOVERNANCE_REQUIRED",
            "PENDING",
            "UNVERIFIED",
            0,
            false)).containsExactly(
                "REQUEST_RESCAN", "DEFER");
        assertThat(service.allowedActions(
            "OBJECTIFICATION_LEDGER_CONFLICT",
            "GOVERNANCE_REQUIRED",
            "PENDING",
            "UNVERIFIED",
            0,
            false)).containsExactly(
                "REQUEST_RESCAN", "DEFER");
        assertThat(service.allowedActions(
            "SOFT_RETIREMENT_CANDIDATE",
            "GOVERNANCE_REQUIRED",
            "PENDING",
            "MEDIUM",
            1,
            true)).doesNotContain("CONFIRM_SOFT_RETIREMENT");
    }

    @Test
    void staleLedgerIssueExplainsAutomaticClosureWithoutClaimingIdentityMerge() {
        StorageFileSourceGovernanceApplicationService service = service();

        assertThat(service.reason(
            "STALE_UNREFERENCED_LEDGER", "AUTO_APPLY_ELIGIBLE"))
            .contains("无对象")
            .contains("无业务引用")
            .doesNotContain("同一资产");
        assertThat(service.suggestedAction(
            "STALE_UNREFERENCED_LEDGER", "AUTO_APPLY_ELIGIBLE"))
            .contains("自动软退役")
            .contains("不会删除");
        assertThat(service.allowedActions(
            "STALE_UNREFERENCED_LEDGER",
            "AUTO_APPLY_ELIGIBLE",
            "PENDING",
            "HIGH",
            0,
            false)).containsExactly("REQUEST_RESCAN", "DEFER");
    }

    @Test
    void notificationFallsBackToSuperAdminsWhenProjectHasNoAdmin() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            java.sql.ResultSet row = mock(java.sql.ResultSet.class);
            if (sql.contains("AS total_groups")) {
                when(row.getLong("total_groups")).thenReturn(2L);
                when(row.getLong("affected_file_count")).thenReturn(5L);
                return List.of(mapper.mapRow(row, 0));
            }
            when(row.getString("aggregation_key")).thenReturn("a".repeat(64));
            when(row.getString("evidence_kind"))
                .thenReturn("OBJECTIFICATION_SOURCE_UNREADABLE");
            when(row.getString("disposition")).thenReturn("GOVERNANCE_REQUIRED");
            when(row.getLong("evidence_version")).thenReturn(9L);
            return List.of(mapper.mapRow(row, 0));
        });
        NotificationApplicationService notifications =
            mock(NotificationApplicationService.class);
        when(notifications.notifyProjectRoleUsers(
            any(), any(), anyString(), anyString(), anyString(), anyString(),
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(0);
        StorageFileSourceGovernanceApplicationService service =
            new StorageFileSourceGovernanceApplicationService(
                jdbcTemplate,
                mock(StorageHighConfidenceSourceGovernanceApplicationService.class),
                notifications,
                mock(AuditLogApplicationService.class),
                new ObjectMapper());

        int projectAdminCount = service.refreshProjectNotification(11L);

        assertThat(projectAdminCount).isZero();
        ArgumentCaptor<String> projectNotificationCode = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> actionUrl = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifyProjectRoleUsers(
            any(), any(), projectNotificationCode.capture(), anyString(), anyString(), anyString(),
            anyString(), anyString(), anyString(), anyString(), anyString(),
            actionUrl.capture());
        assertThat(projectNotificationCode.getValue()).hasSizeLessThanOrEqualTo(96);
        assertThat(actionUrl.getValue())
            .isEqualTo("/data-steward/quality?projectId=11");
        ArgumentCaptor<String> superAdminNotificationCode = ArgumentCaptor.forClass(String.class);
        verify(notifications).notifySuperAdmins(
            superAdminNotificationCode.capture(), anyString(), anyString(), anyString(),
            anyString(), anyString(), anyString(), anyString(),
            anyString(), anyString());
        assertThat(superAdminNotificationCode.getValue()).hasSizeLessThanOrEqualTo(96);
    }

    private StorageFileSourceGovernanceApplicationService service() {
        return new StorageFileSourceGovernanceApplicationService(
            mock(NamedParameterJdbcTemplate.class),
            mock(StorageHighConfidenceSourceGovernanceApplicationService.class),
            mock(NotificationApplicationService.class),
            mock(AuditLogApplicationService.class),
            new ObjectMapper());
    }
}
