package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryQuotaStore.EvictionClaim;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class FileDeliveryQuotaRepository implements FileDeliveryQuotaStore {

    private final NamedParameterJdbcTemplate jdbc;

    FileDeliveryQuotaRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public FileDeliveryDtos.CacheUsageSummary usage(
        FileDeliveryQuotaPolicy policy,
        Instant now
    ) {
        Usage usage = jdbc.queryForObject("""
            SELECT COALESCE(SUM(object_size), 0) AS used_bytes,
                   COALESCE(SUM(CASE WHEN protected_object = 1 THEN object_size ELSE 0 END), 0)
                     AS protected_bytes,
                   COALESCE(SUM(CASE WHEN evictable_object = 1 THEN object_size ELSE 0 END), 0)
                     AS evictable_bytes,
                   COALESCE(SUM(CASE WHEN queued_object = 1 THEN object_size ELSE 0 END), 0)
                     AS queued_bytes
              FROM (
                    SELECT provider_object_ref,
                           MAX(source_size_bytes) AS object_size,
                           MAX(CASE WHEN active_reference_count > 0
                                      OR protected_until > :now
                                      OR state IN ('UPLOADING', 'VERIFYING')
                                    THEN 1 ELSE 0 END) AS protected_object,
                           MAX(CASE WHEN state IN ('READY', 'EVICTABLE')
                                      AND active_reference_count = 0
                                      AND (protected_until IS NULL OR protected_until <= :now)
                                    THEN 1 ELSE 0 END) AS evictable_object,
                           MAX(CASE WHEN state IN ('QUEUED', 'UPLOADING', 'VERIFYING')
                                    THEN 1 ELSE 0 END) AS queued_object
                      FROM data_file_delivery_cache_entries
                     WHERE deleted = 0
                       AND provider_object_ref IS NOT NULL
                       AND state IN ('QUEUED', 'UPLOADING', 'VERIFYING', 'READY',
                                     'EVICTABLE', 'EVICTING')
                     GROUP BY provider_object_ref
                   ) physical_object
            """, new MapSqlParameterSource("now", Timestamp.from(now)),
            (row, number) -> new Usage(
                row.getLong("used_bytes"), row.getLong("protected_bytes"),
                row.getLong("evictable_bytes"), row.getLong("queued_bytes")
            ));
        Usage safe = usage == null ? new Usage(0L, 0L, 0L, 0L) : usage;
        return new FileDeliveryDtos.CacheUsageSummary(
            policy.hardLimitBytes(), policy.cleanupTriggerBytes(), policy.cleanupTargetBytes(),
            safe.usedBytes(), safe.protectedBytes(), safe.evictableBytes(), safe.queuedBytes()
        );
    }

    @Override
    @Transactional
    public List<EvictionClaim> claimEvictions(long bytesToRelease, Instant now, int limit) {
        if (bytesToRelease <= 0L) {
            return List.of();
        }
        jdbc.queryForObject(
            "SELECT row_version FROM data_file_delivery_cache_control WHERE id = 1 FOR UPDATE",
            new MapSqlParameterSource(), Long.class
        );
        List<EvictionClaim> candidates = jdbc.query("""
            SELECT cache.id, cache.row_version, cache.provider_object_ref,
                   cache.source_size_bytes
              FROM data_file_delivery_cache_entries cache
             WHERE cache.deleted = 0
               AND cache.state IN ('READY', 'EVICTABLE')
               AND cache.active_reference_count = 0
               AND (cache.protected_until IS NULL OR cache.protected_until <= :now)
               AND NOT EXISTS (
                    SELECT 1 FROM data_file_share_grants share
                     WHERE share.cache_entry_id = cache.id
                       AND share.deleted = 0
                       AND share.state IN ('PENDING_CACHE', 'ACTIVE')
                       AND share.expires_at > :now
               )
               AND NOT EXISTS (
                    SELECT 1 FROM data_file_share_download_sessions session
                    JOIN data_file_share_grants share ON share.id = session.share_grant_id
                     WHERE share.cache_entry_id = cache.id
                       AND session.deleted = 0 AND session.state = 'ACTIVE'
                       AND session.expires_at > :now
               )
               AND NOT EXISTS (
                    SELECT 1 FROM data_file_delivery_internal_download_sessions session
                     WHERE session.cache_entry_id = cache.id
                       AND session.deleted = 0 AND session.state = 'ACTIVE'
                       AND session.expires_at > :now
               )
             ORDER BY cache.heat_score ASC,
                      cache.last_successful_get_at IS NOT NULL,
                      cache.last_successful_get_at ASC,
                      cache.updated_at ASC, cache.id ASC
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """, new MapSqlParameterSource()
                .addValue("now", Timestamp.from(now))
                .addValue("limit", Math.max(1, Math.min(limit, 1000))),
            (row, number) -> new EvictionClaim(
                row.getLong("id"), row.getLong("row_version"),
                row.getString("provider_object_ref"), row.getLong("source_size_bytes")
            ));
        List<EvictionClaim> claimed = new ArrayList<>();
        long selected = 0L;
        for (EvictionClaim candidate : candidates) {
            if (selected >= bytesToRelease) {
                break;
            }
            int updated = jdbc.update("""
                UPDATE data_file_delivery_cache_entries
                   SET state = 'EVICTING', row_version = row_version + 1
                 WHERE id = :id AND row_version = :rowVersion
                   AND state IN ('READY', 'EVICTABLE')
                   AND active_reference_count = 0 AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("id", candidate.cacheEntryId())
                .addValue("rowVersion", candidate.rowVersion()));
            if (updated == 1) {
                claimed.add(new EvictionClaim(
                    candidate.cacheEntryId(), candidate.rowVersion() + 1,
                    candidate.providerObjectRef(), candidate.sizeBytes()
                ));
                selected = Math.addExact(selected, candidate.sizeBytes());
            }
        }
        return List.copyOf(claimed);
    }

    @Override
    @Transactional
    public void completeEviction(EvictionClaim claim) {
        int updated = jdbc.update("""
            UPDATE data_file_delivery_cache_entries
               SET state = 'DELETED', deleted = 1, deleted_at = CURRENT_TIMESTAMP,
                   provider_object_ref = NULL, uploaded_bytes = 0,
                   row_version = row_version + 1
             WHERE id = :id AND row_version = :rowVersion
               AND state = 'EVICTING' AND active_reference_count = 0 AND deleted = 0
            """, params(claim));
        if (updated != 1) {
            throw new IllegalStateException("file delivery eviction fence changed");
        }
    }

    @Override
    @Transactional
    public void releaseEviction(EvictionClaim claim) {
        jdbc.update("""
            UPDATE data_file_delivery_cache_entries
               SET state = 'READY', failure_code = 'CACHE_PROVIDER_UNAVAILABLE',
                   row_version = row_version + 1
             WHERE id = :id AND row_version = :rowVersion
               AND state = 'EVICTING' AND deleted = 0
            """, params(claim));
    }

    @Override
    @Transactional
    public void recordSuccessfulGet(long cacheEntryId, long bytes, Instant occurredAt) {
        if (bytes <= 0L) {
            return;
        }
        int updated = jdbc.update("""
            UPDATE data_file_delivery_cache_entries
               SET successful_get_count = successful_get_count + 1,
                   successful_get_bytes = successful_get_bytes + :bytes,
                   last_successful_get_at = :occurredAt,
                   heat_score = heat_score + 1,
                   row_version = row_version + 1
             WHERE id = :id AND state IN ('READY', 'EVICTABLE') AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("id", cacheEntryId)
            .addValue("bytes", bytes)
            .addValue("occurredAt", Timestamp.from(occurredAt)));
        if (updated != 1) {
            return;
        }
        jdbc.update("""
            INSERT INTO data_file_delivery_usage_daily (
                usage_date, cache_provider, successful_get_count,
                successful_get_bytes, distinct_cache_entries
            ) VALUES (:usageDate, 'TENCENT_COS', 1, :bytes, 1)
            ON DUPLICATE KEY UPDATE
                successful_get_count = successful_get_count + 1,
                successful_get_bytes = successful_get_bytes + VALUES(successful_get_bytes),
                distinct_cache_entries = (
                    SELECT COUNT(DISTINCT id)
                      FROM data_file_delivery_cache_entries
                     WHERE last_successful_get_at >= :dayStart
                       AND last_successful_get_at < :nextDayStart
                       AND deleted = 0
                )
            """, new MapSqlParameterSource()
            .addValue("usageDate", LocalDate.ofInstant(occurredAt, ZoneOffset.UTC))
            .addValue("bytes", bytes)
            .addValue("dayStart", Timestamp.from(LocalDate.ofInstant(occurredAt, ZoneOffset.UTC)
                .atStartOfDay().toInstant(ZoneOffset.UTC)))
            .addValue("nextDayStart", Timestamp.from(LocalDate.ofInstant(occurredAt, ZoneOffset.UTC)
                .plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC))));
    }

    private static MapSqlParameterSource params(EvictionClaim claim) {
        return new MapSqlParameterSource()
            .addValue("id", claim.cacheEntryId())
            .addValue("rowVersion", claim.rowVersion());
    }

    private record Usage(
        long usedBytes,
        long protectedBytes,
        long evictableBytes,
        long queuedBytes
    ) {
    }
}
