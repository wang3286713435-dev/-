package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.PreparationExpiry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FileSharePreparationDeadlineSchedulerTest {

    @Test
    void expiresPendingPreparationsAndNotifiesTheOriginalCreator() {
        FileShareStore store = mock(FileShareStore.class);
        NotificationApplicationService notifications =
            mock(NotificationApplicationService.class);
        Instant now = Instant.parse("2026-08-21T10:00:00Z");
        PreparationExpiry expiry = new PreparationExpiry(
            42L,
            UUID.fromString("00000000-0000-0000-0000-000000000123"),
            UUID.fromString("00000000-0000-0000-0000-000000000456")
        );
        when(store.failExpiredPreparations(now, 100)).thenReturn(List.of(expiry));
        FileSharePreparationDeadlineScheduler scheduler =
            new FileSharePreparationDeadlineScheduler(
                store, notifications, Clock.fixed(now, ZoneOffset.UTC)
            );

        scheduler.run();

        verify(store).failExpiredPreparations(now, 100);
        verify(notifications).upsertSystemNotification(
            42L,
            "FILE_SHARE_PREPARATION:" + expiry.shareUuid(),
            "FILE_DELIVERY",
            "WARNING",
            "安全分享准备超时",
            "文件在 24 小时内未完成准备，可在文件详情中重试。",
            "DATA_STEWARD",
            "FILE_SHARE_PREPARATION",
            expiry.shareUuid().toString(),
            "查看文件",
            "/data-steward/file-service",
            java.util.Map.of("state", "PREPARATION_FAILED")
        );
    }
}
