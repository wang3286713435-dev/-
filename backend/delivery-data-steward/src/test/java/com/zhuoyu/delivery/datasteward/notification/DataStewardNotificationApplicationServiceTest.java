package com.zhuoyu.delivery.datasteward.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.notification.dto.DataStewardNotificationDtos.DataStewardNotificationRefreshResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageRelocationAmbiguityApplicationService;
import java.util.List;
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
}
