package com.zhuoyu.delivery.core.notification.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class NotificationApplicationServiceTest {

    @Test
    void systemNotificationUpsertIsAtomicAndRestoresSoftDeletedRows() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        NotificationApplicationService service = new NotificationApplicationService(jdbcTemplate);

        service.upsertSystemNotification(
            7L,
            "TEST:USER:7",
            "TEST",
            "WARNING",
            "待处理",
            "请处理",
            "TEST",
            "PROJECT",
            "503",
            "去处理",
            "/test",
            Map.of("projectId", 503L)
        );

        verify(jdbcTemplate).update(
            contains("ON DUPLICATE KEY UPDATE"),
            any(MapSqlParameterSource.class)
        );
        verify(jdbcTemplate).update(
            contains("deleted = 0"),
            any(MapSqlParameterSource.class)
        );
    }
}
