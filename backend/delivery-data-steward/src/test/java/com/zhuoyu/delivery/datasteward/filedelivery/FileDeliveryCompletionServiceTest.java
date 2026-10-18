package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.AttemptClaim;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class FileDeliveryCompletionServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-20T10:00:00Z");

    @Test
    void readyActivatesPendingSharesAndUpsertsOneStableNotification() {
        FileShareStore shares = mock(FileShareStore.class);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        NotificationApplicationService notifications = mock(NotificationApplicationService.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                RowMapper<?> mapper = invocation.getArgument(2);
                java.sql.ResultSet row = mock(java.sql.ResultSet.class);
                when(row.getLong("recipient_user_id")).thenReturn(88L);
                when(row.getString("cache_uuid")).thenReturn(
                    "10000000-0000-0000-0000-000000000001"
                );
                return List.of(mapper.mapRow(row, 0));
            });
        FileDeliveryCompletionService service = new FileDeliveryCompletionService(
            store, shares, notifications, jdbc, Clock.fixed(NOW, ZoneOffset.UTC)
        );
        AttemptClaim claim = FileDeliveryWorkerFixtures.claim("upload-1");

        service.ready(claim);

        verify(store).markReady(claim);
        verify(shares).activatePending(claim.cacheEntryId(), NOW);
        verify(notifications).upsertSystemNotification(
            eq(88L), eq("FILE_DELIVERY:10000000-0000-0000-0000-000000000001"),
            eq("FILE_DELIVERY"), eq("INFO"), eq("高速文件已准备完成"),
            any(), eq("DATA_STEWARD"), eq("FILE_DELIVERY_PREPARATION"),
            eq("10000000-0000-0000-0000-000000000001"), eq("查看文件"),
            eq("/data-steward/file-service"), eq(java.util.Map.of("state", "READY"))
        );
    }

    @Test
    void terminalUploadFailureKeepsTheShareRetryableInTheSameTransactionBoundary() {
        FileShareStore shares = mock(FileShareStore.class);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        NotificationApplicationService notifications = mock(NotificationApplicationService.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        FileDeliveryCompletionService service = new FileDeliveryCompletionService(
            store, shares, notifications, jdbc, Clock.fixed(NOW, ZoneOffset.UTC)
        );
        AttemptClaim claim = FileDeliveryWorkerFixtures.claim("upload-1");

        service.failed(claim, "CACHE_UPLOAD_FAILED");

        verify(store).fail(claim, "CACHE_UPLOAD_FAILED");
        verify(shares).failPending(claim.cacheEntryId(), false);
    }

    @Test
    void sourceVersionFailurePermanentlyInvalidatesThePendingShare() {
        FileShareStore shares = mock(FileShareStore.class);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        NotificationApplicationService notifications = mock(NotificationApplicationService.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        FileDeliveryCompletionService service = new FileDeliveryCompletionService(
            store, shares, notifications, jdbc, Clock.fixed(NOW, ZoneOffset.UTC)
        );
        AttemptClaim claim = FileDeliveryWorkerFixtures.claim("upload-1");

        service.failed(claim, "SOURCE_VERSION_CHANGED");

        verify(store).fail(claim, "SOURCE_VERSION_CHANGED");
        verify(shares).failPending(claim.cacheEntryId(), true);
    }
}
