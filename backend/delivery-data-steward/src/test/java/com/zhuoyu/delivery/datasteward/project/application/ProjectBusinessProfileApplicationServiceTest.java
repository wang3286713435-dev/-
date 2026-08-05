package com.zhuoyu.delivery.datasteward.project.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileUpdateRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class ProjectBusinessProfileApplicationServiceTest {

    private NamedParameterJdbcTemplate jdbcTemplate;
    private AuditLogApplicationService auditLogApplicationService;
    private SystemRoleApplicationService systemRoles;
    private ProjectBusinessProfileApplicationService service;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        auditLogApplicationService = mock(AuditLogApplicationService.class);
        systemRoles = mock(SystemRoleApplicationService.class);
        service = new ProjectBusinessProfileApplicationService(
            jdbcTemplate,
            auditLogApplicationService,
            systemRoles
        );
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void ordinaryEmployeeJsonContainsNoBusinessFields() throws Exception {
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper mapper = invocation.getArgument(2);
            if (sql.contains("FROM core_projects")) {
                return List.of(mapper.mapRow(projectResult(), 0));
            }
            if (sql.contains("FROM core_users")) {
                return List.of(mapper.mapRow(userResult("employee"), 0));
            }
            if (sql.contains("AS member_count")) {
                return List.of(mapper.mapRow(membersResult(), 0));
            }
            if (sql.contains("FROM core_project_business_profiles")) {
                return List.of(mapper.mapRow(profileResult(), 0));
            }
            throw new AssertionError("Unexpected query: " + sql);
        }).when(jdbcTemplate).query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        );
        when(jdbcTemplate.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            eq(Integer.class)
        )).thenAnswer(invocation -> {
            MapSqlParameterSource params = invocation.getArgument(1);
            return params.getValue("roleCode") == null ? 1 : 0;
        });

        Object response = service.getBusinessProfile(7L, 503L);
        JsonNode json = new ObjectMapper().valueToTree(response);

        assertThat(json.properties().stream().map(java.util.Map.Entry::getKey).toList())
            .containsExactlyInAnyOrder("projectId", "projectCode", "projectName", "membersSummary");
        assertThat(json.path("projectId").longValue()).isEqualTo(503L);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void canonicalProjectOwnerCanReadFinancialProfile() throws Exception {
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper mapper = invocation.getArgument(2);
            if (sql.contains("FROM core_projects")) {
                return List.of(mapper.mapRow(projectResult(), 0));
            }
            if (sql.contains("AS member_count")) {
                return List.of(mapper.mapRow(membersResult(), 0));
            }
            if (sql.contains("FROM core_project_business_profiles")) {
                return List.of(mapper.mapRow(profileResult(), 0));
            }
            throw new AssertionError("Unexpected query: " + sql);
        }).when(jdbcTemplate).query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        );
        when(jdbcTemplate.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            eq(Integer.class)
        )).thenAnswer(invocation -> {
            MapSqlParameterSource params = invocation.getArgument(1);
            Object roleCode = params.getValue("roleCode");
            return roleCode == null || "PROJECT_OWNER".equals(roleCode) ? 1 : 0;
        });

        JsonNode json = new ObjectMapper().findAndRegisterModules()
            .valueToTree(service.getBusinessProfile(7L, 503L));

        assertThat(json.path("financialVisible").booleanValue()).isTrue();
        assertThat(json.path("editable").booleanValue()).isTrue();
        assertThat(json.path("contractAmount").decimalValue()).isEqualByComparingTo("1000000.00");
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void sameExpectedVersionAllowsOneUpdateAndConflictCarriesLatestProfile() throws Exception {
        when(systemRoles.isSuperAdmin(7L)).thenReturn(true);
        AtomicReference<StoredProfile> stored = new AtomicReference<>(
            new StoredProfile(8L, new BigDecimal("400000.00"))
        );
        CyclicBarrier updateBarrier = new CyclicBarrier(2);
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper mapper = invocation.getArgument(2);
            if (sql.contains("FROM core_projects")) {
                return List.of(mapper.mapRow(projectResult(), 0));
            }
            if (sql.contains("FROM core_users")) {
                return List.of(mapper.mapRow(userResult("admin"), 0));
            }
            if (sql.contains("AS member_count")) {
                return List.of(mapper.mapRow(membersResult(), 0));
            }
            if (sql.contains("FROM core_project_business_profiles")) {
                return List.of(mapper.mapRow(profileResult(stored.get()), 0));
            }
            throw new AssertionError("Unexpected query: " + sql);
        }).when(jdbcTemplate).query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        );
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource params = invocation.getArgument(1);
            updateBarrier.await(5, TimeUnit.SECONDS);
            if (!sql.stripLeading().startsWith("UPDATE core_project_business_profiles")) {
                return 1;
            }
            long expectedVersion = ((Number) params.getValue("expectedVersion")).longValue();
            StoredProfile before = stored.get();
            if (before.rowVersion() != expectedVersion) {
                return 0;
            }
            StoredProfile after = new StoredProfile(
                expectedVersion + 1,
                (BigDecimal) params.getValue("receivedAmount")
            );
            return stored.compareAndSet(before, after) ? 1 : 0;
        }).when(jdbcTemplate).update(anyString(), any(MapSqlParameterSource.class));

        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        ProjectBusinessProfileUpdateRequest request = objectMapper.readValue("""
            {
              "expectedVersion": 8,
              "budgetAmount": 1200000.00,
              "contractAmount": 1000000.00,
              "receivedAmount": 500000.00,
              "paymentStatus": "PARTIAL",
              "currencyCode": "CNY"
            }
            """, ProjectBusinessProfileUpdateRequest.class);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<UpdateAttempt> attempts;
        try {
            Future<UpdateAttempt> first = executor.submit(() -> updateAttempt(request));
            Future<UpdateAttempt> second = executor.submit(() -> updateAttempt(request));
            attempts = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        List<UpdateAttempt> successes = attempts.stream().filter(attempt -> attempt.error() == null).toList();
        List<UpdateAttempt> conflicts = attempts.stream().filter(attempt -> attempt.error() != null).toList();
        assertThat(successes).hasSize(1);
        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.getFirst().error().getCode()).isEqualTo("COLLAB_BUSINESS_VERSION_CONFLICT");
        assertThat(conflicts.getFirst().error().getStatus()).isEqualTo(HttpStatus.CONFLICT);

        JsonNode successJson = objectMapper.valueToTree(successes.getFirst().response());
        assertThat(successJson.path("rowVersion").longValue()).isEqualTo(9L);
        assertThat(successJson.path("receivedAmount").decimalValue())
            .isEqualByComparingTo("500000.00");

        Object latestProfile = conflicts.getFirst().error().getClass()
            .getMethod("latestProfile")
            .invoke(conflicts.getFirst().error());
        JsonNode latestJson = objectMapper.valueToTree(latestProfile);
        assertThat(latestJson.path("rowVersion").longValue()).isEqualTo(9L);
        assertThat(latestJson.path("receivedAmount").decimalValue())
            .isEqualByComparingTo("500000.00");
        verify(auditLogApplicationService, times(1)).record(
            eq(503L),
            eq("data-steward"),
            eq("project.business-profile.update"),
            eq("PROJECT_BUSINESS_PROFILE"),
            eq("503"),
            eq(7L),
            any()
        );
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void concurrentFirstCreateUsesProjectUniqueKeyAndReturnsLatestConflict() throws Exception {
        when(systemRoles.isSuperAdmin(7L)).thenReturn(true);
        AtomicReference<StoredProfile> stored = new AtomicReference<>();
        CyclicBarrier initialReadBarrier = new CyclicBarrier(2);
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper mapper = invocation.getArgument(2);
            if (sql.contains("FROM core_projects")) {
                return List.of(mapper.mapRow(projectResult(), 0));
            }
            if (sql.contains("FROM core_users")) {
                return List.of(mapper.mapRow(userResult("admin"), 0));
            }
            if (sql.contains("AS member_count")) {
                return List.of(mapper.mapRow(membersResult(), 0));
            }
            if (sql.contains("FROM core_project_business_profiles")) {
                if (!sql.contains("FOR UPDATE")) {
                    initialReadBarrier.await(5, TimeUnit.SECONDS);
                    return List.of();
                }
                return List.of(mapper.mapRow(profileResult(stored.get()), 0));
            }
            throw new AssertionError("Unexpected query: " + sql);
        }).when(jdbcTemplate).query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        );
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource params = invocation.getArgument(1);
            if (sql.stripLeading().startsWith("UPDATE core_project_business_profiles")) {
                throw new AssertionError("A missing profile must be claimed by its project unique key directly");
            }
            StoredProfile created = new StoredProfile(
                1L,
                (BigDecimal) params.getValue("receivedAmount")
            );
            if (stored.compareAndSet(null, created)) {
                return 1;
            }
            throw new DuplicateKeyException("duplicate project business profile");
        }).when(jdbcTemplate).update(anyString(), any(MapSqlParameterSource.class));

        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        ProjectBusinessProfileUpdateRequest request = objectMapper.readValue("""
            {
              "expectedVersion": 0,
              "budgetAmount": 1200000.00,
              "contractAmount": 1000000.00,
              "receivedAmount": 100000.00,
              "paymentStatus": "PARTIAL",
              "currencyCode": "CNY"
            }
            """, ProjectBusinessProfileUpdateRequest.class);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<UpdateAttempt> attempts;
        try {
            Future<UpdateAttempt> first = executor.submit(() -> updateAttempt(request));
            Future<UpdateAttempt> second = executor.submit(() -> updateAttempt(request));
            attempts = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        assertThat(attempts.stream().filter(attempt -> attempt.error() == null)).hasSize(1);
        UpdateAttempt conflict = attempts.stream()
            .filter(attempt -> attempt.error() != null)
            .findFirst()
            .orElseThrow();
        assertThat(conflict.error().getCode()).isEqualTo("COLLAB_BUSINESS_VERSION_CONFLICT");
        Object latestProfile = conflict.error().getClass().getMethod("latestProfile").invoke(conflict.error());
        assertThat(objectMapper.valueToTree(latestProfile).path("rowVersion").longValue()).isEqualTo(1L);
        verify(auditLogApplicationService, times(1)).record(
            eq(503L), any(), any(), any(), any(), eq(7L), any()
        );
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void legacyUpdateCannotOverwriteDerivedSummaryAfterStageLedgerExists() throws Exception {
        when(systemRoles.isSuperAdmin(7L)).thenReturn(true);
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper mapper = invocation.getArgument(2);
            if (sql.contains("FROM core_projects")) {
                return List.of(mapper.mapRow(projectResult(), 0));
            }
            if (sql.contains("FROM core_project_business_profiles")) {
                return List.of(mapper.mapRow(profileResult(), 0));
            }
            if (sql.contains("AS member_count")) {
                return List.of(mapper.mapRow(membersResult(), 0));
            }
            throw new AssertionError("Unexpected query: " + sql);
        }).when(jdbcTemplate).query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        );
        when(jdbcTemplate.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            eq(Integer.class)
        )).thenReturn(6);

        ProjectBusinessProfileUpdateRequest request = new ProjectBusinessProfileUpdateRequest(
            0L,
            new BigDecimal("1200000.00"),
            new BigDecimal("1000000.00"),
            new BigDecimal("500000.00"),
            "建设单位",
            new BigDecimal("65.00"),
            new BigDecimal("50.00"),
            "PARTIAL",
            null,
            null,
            null,
            null,
            "CNY",
            "兼容字段备注",
            "{\"tampered\":true}",
            null
        );

        assertThatThrownBy(() -> service.updateBusinessProfile(7L, 503L, request))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("PROJECT_CONTRACT_DERIVED_FIELD_READ_ONLY");
    }

    private UpdateAttempt updateAttempt(ProjectBusinessProfileUpdateRequest request) {
        try {
            return new UpdateAttempt(service.updateBusinessProfile(7L, 503L, request), null);
        } catch (BusinessException exception) {
            return new UpdateAttempt(null, exception);
        }
    }

    private ResultSet projectResult() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(503L);
        when(resultSet.getString("code")).thenReturn("P-503");
        when(resultSet.getString("name")).thenReturn("协同项目");
        return resultSet;
    }

    private ResultSet userResult(String username) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getString("username")).thenReturn(username);
        return resultSet;
    }

    private ResultSet membersResult() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getInt("member_count")).thenReturn(4);
        when(resultSet.getInt("project_admin_count")).thenReturn(1);
        when(resultSet.getInt("delivery_engineer_count")).thenReturn(2);
        when(resultSet.getInt("viewer_count")).thenReturn(1);
        return resultSet;
    }

    private ResultSet profileResult() throws Exception {
        return profileResult(new StoredProfile(0L, new BigDecimal("400000.00")));
    }

    private ResultSet profileResult(StoredProfile stored) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getString("contract_client_name")).thenReturn("建设单位");
        when(resultSet.getBigDecimal("budget_amount")).thenReturn(new BigDecimal("1200000.00"));
        when(resultSet.getBigDecimal("contract_amount")).thenReturn(new BigDecimal("1000000.00"));
        when(resultSet.getBigDecimal("received_amount")).thenReturn(stored.receivedAmount());
        when(resultSet.getBigDecimal("project_progress_percent")).thenReturn(new BigDecimal("65.00"));
        when(resultSet.getBigDecimal("source_payment_progress_percent")).thenReturn(new BigDecimal("40.00"));
        when(resultSet.getString("payment_status")).thenReturn("PARTIAL");
        when(resultSet.getString("currency_code")).thenReturn("CNY");
        when(resultSet.getString("business_remark")).thenReturn("按计划推进");
        when(resultSet.getString("profile_source")).thenReturn("PLATFORM");
        when(resultSet.getLong("row_version")).thenReturn(stored.rowVersion());
        return resultSet;
    }

    private record StoredProfile(long rowVersion, BigDecimal receivedAmount) {
    }

    private record UpdateAttempt(Object response, BusinessException error) {
    }
}
