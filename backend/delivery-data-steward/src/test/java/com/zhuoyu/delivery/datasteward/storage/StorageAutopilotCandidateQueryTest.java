package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class StorageAutopilotCandidateQueryTest {
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void statisticsAreDrivenByAuthorizedProjectsBeforeSourceBindings() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(any(String.class), any(MapSqlParameterSource.class), eq(Boolean.class))).thenReturn(true);
        when(jdbc.query(any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());

        ReflectionTestUtils.invokeMethod(service(jdbc), "autopilotCandidateStats", 11L);

        var query = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(query.capture(), any(MapSqlParameterSource.class), any(RowMapper.class));
        assertThat(query.getValue().replaceAll("\\s+", " "))
            .contains("FROM ( SELECT DISTINCT project_id FROM core_user_project_roles")
            .contains(") upr JOIN data_file_source_bindings binding")
            .contains("user_id = :userId").contains("SELECT STRAIGHT_JOIN");
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void ambiguityIsMaterializedOnceInsteadOfUsingAnOrCorrelatedSubquery() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(any(String.class), any(MapSqlParameterSource.class), eq(Boolean.class))).thenReturn(true);
        when(jdbc.query(any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());

        ReflectionTestUtils.invokeMethod(service(jdbc), "autopilotCandidateStats", 11L);

        var query = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(query.capture(), any(MapSqlParameterSource.class), any(RowMapper.class));
        assertThat(query.getValue().replaceAll("\\s+", " "))
            .contains("SELECT source_file_id AS file_id FROM data_storage_reconciliation_items")
            .contains("UNION SELECT candidate_file_id AS file_id")
            .contains("ambiguous_file.file_id IS NULL")
            .doesNotContain("governance.source_file_id = f.id OR governance.candidate_file_id = f.id");
    }

    @Test
    void broadPreflightAlsoUsesAuthorizedProjectsAsItsDrivingTable() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);

        ReflectionTestUtils.invokeMethod(service(jdbc), "hasPotentialAutopilotCandidates", 11L);

        var query = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(query.capture(), any(MapSqlParameterSource.class), eq(Boolean.class));
        assertThat(query.getValue().replaceAll("\\s+", " "))
            .contains("SELECT STRAIGHT_JOIN 1 FROM ( SELECT DISTINCT project_id")
            .contains(") upr JOIN data_file_source_bindings binding")
            .contains("binding.source_state = 'SOURCE_ACTIVE'")
            .contains("binding.stable_observation_count >= 2");
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void statsAndExecutableRowsUseTheSameVerifiedPublicationScopeForHistoricalFailures() {
        for (String method : List.of("autopilotCandidateStats", "autopilotCandidateRows")) {
            var jdbc = mock(NamedParameterJdbcTemplate.class);
            when(jdbc.queryForObject(any(String.class), any(MapSqlParameterSource.class), eq(Boolean.class))).thenReturn(true);
            when(jdbc.query(any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
            if (method.endsWith("Stats")) ReflectionTestUtils.invokeMethod(service(jdbc), method, 11L);
            else ReflectionTestUtils.invokeMethod(service(jdbc), method, 11L, 512L, 10);
            var query = ArgumentCaptor.forClass(String.class);
            verify(jdbc).query(query.capture(), any(MapSqlParameterSource.class), any(RowMapper.class));
            assertThat(query.getValue()).contains("verified_success", "published_revision", "published_binding")
                .contains("f.logical_quarantine_record_id IS NULL")
                .doesNotContain("COALESCE(migration.pending_or_failed, 0)");
        }
    }

    private static StorageMigrationApplicationService service(NamedParameterJdbcTemplate jdbc) {
        return new StorageMigrationApplicationService(jdbc, mock(AssetApplicationService.class),
            mock(StorageService.class), mock(AuditLogApplicationService.class), mock(PlatformTransactionManager.class),
            mock(SystemRoleApplicationService.class), mock(ObjectifiedFileRevisionProjector.class));
    }
}
