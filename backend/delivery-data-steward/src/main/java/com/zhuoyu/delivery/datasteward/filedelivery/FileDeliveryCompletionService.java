package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.AttemptClaim;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class FileDeliveryCompletionService {

    private static final Logger log = LoggerFactory.getLogger(FileDeliveryCompletionService.class);

    private final FileDeliveryCacheStore store;
    private final FileShareStore shares;
    private final NotificationApplicationService notifications;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public FileDeliveryCompletionService(
        FileDeliveryCacheStore store,
        FileShareStore shares,
        NotificationApplicationService notifications,
        NamedParameterJdbcTemplate jdbc
    ) {
        this(store, shares, notifications, jdbc, Clock.systemUTC());
    }

    FileDeliveryCompletionService(
        FileDeliveryCacheStore store,
        FileShareStore shares,
        NotificationApplicationService notifications,
        NamedParameterJdbcTemplate jdbc,
        Clock clock
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.shares = Objects.requireNonNull(shares, "shares");
        this.notifications = Objects.requireNonNull(notifications, "notifications");
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Transactional
    void ready(AttemptClaim claim) {
        store.markReady(claim);
        shares.activatePending(claim.cacheEntryId(), clock.instant());
        notifySafely(claim, "READY", null);
    }

    @Transactional
    void failed(AttemptClaim claim, String errorCode) {
        store.fail(claim, errorCode);
        shares.failPending(
            claim.cacheEntryId(),
            "SOURCE_VERSION_CHANGED".equals(errorCode)
        );
        notifySafely(claim, "FAILED", errorCode);
    }

    private void notifySafely(AttemptClaim claim, String state, String errorCode) {
        try {
            List<Recipient> rows = jdbc.query("""
                SELECT DISTINCT recipient_user_id, cache_uuid
                  FROM (
                        SELECT share.created_by AS recipient_user_id,
                               cache.cache_uuid
                          FROM data_file_delivery_cache_entries cache
                          JOIN data_file_share_grants share
                            ON share.cache_entry_id = cache.id
                           AND share.deleted = 0
                         WHERE cache.id = :id AND cache.deleted = 0
                        UNION ALL
                        SELECT cache.requested_by AS recipient_user_id,
                               cache.cache_uuid
                          FROM data_file_delivery_cache_entries cache
                         WHERE cache.id = :id AND cache.deleted = 0
                           AND NOT EXISTS (
                               SELECT 1 FROM data_file_share_grants share
                                WHERE share.cache_entry_id = cache.id
                                  AND share.deleted = 0
                           )
                       ) recipients
                 LIMIT 100
                """, new MapSqlParameterSource("id", claim.cacheEntryId()),
                (row, number) -> new Recipient(
                    row.getLong("recipient_user_id"), row.getString("cache_uuid")
                ));
            if (rows.isEmpty()) {
                return;
            }
            boolean ready = "READY".equals(state);
            for (Recipient recipient : rows) {
                String code = "FILE_DELIVERY:" + recipient.cacheUuid();
                notifications.upsertSystemNotification(
                    recipient.userId(), code, "FILE_DELIVERY",
                    ready ? "INFO" : "WARNING",
                    ready ? "高速文件已准备完成" : "高速文件准备失败",
                    ready ? "文件已可用于高速下载和安全分享。" : "文件准备失败，可稍后重试。",
                    "DATA_STEWARD", "FILE_DELIVERY_PREPARATION", recipient.cacheUuid(),
                    "查看文件", "/data-steward/file-service",
                    errorCode == null ? Map.of("state", state)
                        : Map.of("state", state, "errorCode", errorCode)
                );
            }
        } catch (RuntimeException exception) {
            log.warn("File delivery notification failed state={} type={}",
                state, exception.getClass().getSimpleName());
        }
    }

    private record Recipient(long userId, String cacheUuid) {
    }
}
