package com.zhuoyu.delivery.datasteward.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.notification.dto.DataStewardNotificationDtos.DataStewardNotificationRefreshResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageRelocationAmbiguityApplicationService;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class DataStewardNotificationApplicationServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void hourlyRefreshIncludesFileSourceGovernanceWithoutChangingResponseContract() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        NotificationApplicationService notificationApplicationService =
            mock(NotificationApplicationService.class);
        StorageRelocationAmbiguityApplicationService relocationService =
            mock(StorageRelocationAmbiguityApplicationService.class);
        StorageFileSourceGovernanceApplicationService governanceService =
            mock(StorageFileSourceGovernanceApplicationService.class);
        when(jdbcTemplate.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenReturn(List.of());

        DataStewardNotificationApplicationService service =
            new DataStewardNotificationApplicationService(
                jdbcTemplate,
                notificationApplicationService,
                relocationService,
                governanceService,
                mock(SystemRoleApplicationService.class),
                true);

        DataStewardNotificationRefreshResponse response = service.refreshSystemNotifications();

        assertThat(response.paymentRiskProjectCount()).isZero();
        assertThat(response.paymentNotificationCount()).isZero();
        assertThat(response.objectificationFailureProjectCount()).isZero();
        assertThat(response.objectificationNotificationCount()).isZero();
        verify(relocationService).refreshAllNotifications();
        verify(governanceService).refreshPendingProjectNotifications(25);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void configuredLeadWindowNotifiesProjectManagersAndLinksToContractTab() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        NotificationApplicationService notificationApplicationService =
            mock(NotificationApplicationService.class);
        StorageRelocationAmbiguityApplicationService relocationService =
            mock(StorageRelocationAmbiguityApplicationService.class);
        StorageFileSourceGovernanceApplicationService governanceService =
            mock(StorageFileSourceGovernanceApplicationService.class);
        ResultSet payment = mock(ResultSet.class);
        when(payment.getLong("project_id")).thenReturn(503L);
        when(payment.getString("project_code")).thenReturn("P-503");
        when(payment.getString("project_name")).thenReturn("启航华居项目");
        when(payment.getBigDecimal("contract_amount"))
            .thenReturn(new java.math.BigDecimal("1000000.00"));
        when(payment.getBigDecimal("received_amount"))
            .thenReturn(new java.math.BigDecimal("400000.00"));
        when(payment.getBigDecimal("source_payment_progress_percent"))
            .thenReturn(new java.math.BigDecimal("40.00"));
        when(payment.getString("payment_status")).thenReturn("PARTIAL");
        when(payment.getDate("expected_payment_date"))
            .thenReturn(java.sql.Date.valueOf("2026-08-12"));
        when(payment.getInt("payment_reminder_lead_days")).thenReturn(7);
        when(payment.getString("next_incomplete_stage_name")).thenReturn("方案成果款");
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper mapper = invocation.getArgument(2);
            if (sql.contains("FROM core_project_business_profiles")) {
                return List.of(mapper.mapRow(payment, 0));
            }
            return List.of();
        }).when(jdbcTemplate).query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        );
        when(notificationApplicationService.notifyProjectRoleUsers(
            any(), any(), anyString(), anyString(), anyString(), anyString(), anyString(),
            anyString(), anyString(), anyString(), anyString(), anyString()
        )).thenReturn(2);

        DataStewardNotificationApplicationService service =
            new DataStewardNotificationApplicationService(
                jdbcTemplate,
                notificationApplicationService,
                relocationService,
                governanceService,
                mock(SystemRoleApplicationService.class),
                true,
                Clock.fixed(Instant.parse("2026-08-05T00:00:00Z"), ZoneOffset.UTC)
            );

        DataStewardNotificationRefreshResponse response = service.refreshSystemNotifications();

        assertThat(response.paymentRiskProjectCount()).isEqualTo(1);
        assertThat(response.paymentNotificationCount()).isEqualTo(2);
        verify(notificationApplicationService).notifyProjectRoleUsers(
            eq(503L),
            eq(Set.of("PROJECT_OWNER", "PROJECT_ADMIN")),
            eq("PAYMENT_RISK:PROJECT:503:DATE:2026-08-12"),
            eq("PAYMENT_DUE_SOON"),
            eq("WARNING"),
            eq("项目回款即将到期"),
            contains("方案成果款"),
            eq("project-contract"),
            eq("PROJECT"),
            eq("503"),
            eq("查看合同额"),
            eq("/data-steward/assets/503?tab=contract")
        );
    }
}
