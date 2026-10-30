package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    prefix = "delivery.file-delivery",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = false
)
@FileWork(FileWorkGate.Kind.CLEANUP)
class FileSharePreparationDeadlineScheduler {

    private static final Logger log =
        LoggerFactory.getLogger(FileSharePreparationDeadlineScheduler.class);

    private final FileShareStore shares;
    private final NotificationApplicationService notifications;
    private final Clock clock;

    @Autowired
    public FileSharePreparationDeadlineScheduler(
        FileShareStore shares,
        NotificationApplicationService notifications
    ) {
        this(shares, notifications, Clock.systemUTC());
    }

    FileSharePreparationDeadlineScheduler(
        FileShareStore shares,
        NotificationApplicationService notifications,
        Clock clock
    ) {
        this.shares = Objects.requireNonNull(shares, "shares");
        this.notifications = Objects.requireNonNull(notifications, "notifications");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Scheduled(
        initialDelayString = "${delivery.file-delivery.share-deadline-initial-delay-ms:60000}",
        fixedDelayString = "${delivery.file-delivery.share-deadline-delay-ms:60000}"
    )
    void run() {
        for (FileShareStore.PreparationExpiry expiry
            : shares.failExpiredPreparations(clock.instant(), 100)) {
            notifyFailure(expiry);
        }
    }

    private void notifyFailure(FileShareStore.PreparationExpiry expiry) {
        try {
            notifications.upsertSystemNotification(
                expiry.creatorId(),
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
                Map.of("state", "PREPARATION_FAILED")
            );
        } catch (RuntimeException exception) {
            log.warn(
                "File share preparation timeout notification failed type={}",
                exception.getClass().getSimpleName()
            );
        }
    }
}
