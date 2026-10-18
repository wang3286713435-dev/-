package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class FileShareRepository implements FileShareStore {

    private static final String SHARE_SELECT = """
        SELECT share.id, share.share_uuid, share.cache_entry_id,
               share.project_id, share.file_id, share.revision_id,
               share.source_checksum, share.opaque_file_id, share.opaque_revision_id,
               share.created_by, share.file_name, share.size_bytes, share.mime_type,
               share.expires_at, share.max_downloads, share.used_downloads,
               share.requested_expiry_days, share.preparation_deadline_at,
               share.activated_at,
               share.state, share.extract_code_digest,
               share.extract_code_ciphertext, share.extract_code_nonce,
               share.extract_code_key_version, share.created_at,
               cache.state AS cache_state, cache.provider_object_ref,
               cache.uploaded_bytes AS cache_uploaded_bytes,
               cache.last_progress_at AS cache_last_progress_at
          FROM data_file_share_grants share
          JOIN data_file_delivery_cache_entries cache
            ON cache.id = share.cache_entry_id
           AND cache.project_id = share.project_id
           AND cache.file_id = share.file_id
           AND cache.revision_id = share.revision_id
           AND cache.source_checksum = share.source_checksum
         WHERE share.deleted = 0 AND cache.deleted = 0
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    FileShareRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    @Override
    @Transactional
    public ShareSnapshot replaceActive(CreateShareRecord record) {
        lockCurrentFile(record);
        List<ActiveShare> replaced = lockActiveShares(record);
        lockCacheEntry(record);
        revokeReplacedShares(replaced);
        return insertShare(record);
    }

    @Override
    @Transactional
    public ShareResolution resolveActive(CreateShareRecord record, Instant now) {
        Objects.requireNonNull(now, "now");
        lockCurrentFile(record);
        List<ActiveShare> active = lockActiveShares(record);
        lockCacheEntry(record);
        if (active.size() == 1) {
            Optional<ShareSnapshot> existing = findById(active.getFirst().shareId());
            if (existing.isPresent() && reusable(existing.get(), record, now)) {
                return new ShareResolution(existing.get(), true);
            }
        }
        revokeReplacedShares(active);
        return new ShareResolution(insertShare(record), false);
    }

    private ShareSnapshot insertShare(CreateShareRecord record) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_share_grants (
                share_uuid, public_token_digest, extract_code_digest,
                extract_code_ciphertext, extract_code_nonce, extract_code_key_version,
                cache_entry_id, project_id, file_id, revision_id, source_checksum,
                opaque_file_id, opaque_revision_id, created_by, source_client,
                file_name, size_bytes, mime_type, expires_at,
                requested_expiry_days, preparation_deadline_at, activated_at,
                max_downloads, used_downloads, state
            ) VALUES (
                :shareUuid, :publicTokenDigest, :extractCodeDigest,
                :extractCodeCiphertext, :extractCodeNonce, :extractCodeKeyVersion,
                :cacheEntryId, :projectId, :fileId, :revisionId, :checksum,
                :opaqueFileId, :opaqueRevisionId, :createdBy, :sourceClient,
                :fileName, :sizeBytes, :mimeType, :expiresAt,
                :requestedExpiryDays, :preparationDeadlineAt, :activatedAt,
                :maxDownloads, 0, :state
            )
            """, parameters(record), keyHolder, new String[] {"id"});
        long shareId = Objects.requireNonNull(keyHolder.getKey(), "share id").longValue();
        int cacheUpdated = jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET active_reference_count = active_reference_count + 1,
                   protected_until = GREATEST(
                       COALESCE(protected_until, :protectedUntil), :protectedUntil
                   ),
                   row_version = row_version + 1
             WHERE id = :cacheEntryId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", record.cacheEntryId())
            .addValue("protectedUntil", Timestamp.from(protectionUntil(record))));
        if (cacheUpdated != 1) {
            throw sourceInvalid();
        }
        return findById(shareId).orElseThrow();
    }

    private static boolean reusable(
        ShareSnapshot share,
        CreateShareRecord requested,
        Instant now
    ) {
        return ("ACTIVE".equals(share.state()) || "PENDING_CACHE".equals(share.state()))
            && usableWindow(share, now)
            && share.usedDownloads() < share.maxDownloads()
            && share.cacheEntryId() == requested.cacheEntryId()
            && share.projectId() == requested.projectId()
            && share.fileId() == requested.fileId()
            && share.revisionId() == requested.revisionId()
            && share.createdBy() == requested.createdBy()
            && Objects.equals(share.checksum(), requested.checksum())
            && Objects.equals(share.opaqueFileId(), requested.opaqueFileId())
            && Objects.equals(share.opaqueRevisionId(), requested.opaqueRevisionId())
            && hasText(share.extractCodeCiphertext())
            && hasText(share.extractCodeNonce())
            && hasText(share.extractCodeKeyVersion());
    }

    private static boolean usableWindow(ShareSnapshot share, Instant now) {
        if ("ACTIVE".equals(share.state())) {
            return share.expiresAt() != null && share.expiresAt().isAfter(now);
        }
        return share.preparationDeadlineAt() != null
            && share.preparationDeadlineAt().isAfter(now);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private void lockCurrentFile(CreateShareRecord record) {
        List<Long> files = jdbcTemplate.query("""
            SELECT id
              FROM data_file_resources
             WHERE id = :fileId AND project_id = :projectId
               AND current_revision_id = :revisionId AND deleted = 0
             FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("fileId", record.fileId())
            .addValue("projectId", record.projectId())
            .addValue("revisionId", record.revisionId()),
            (row, rowNumber) -> row.getLong("id"));
        if (files.size() != 1) {
            throw sourceInvalid();
        }
    }

    private void lockCacheEntry(CreateShareRecord record) {
        List<Long> caches = jdbcTemplate.query("""
            SELECT id
              FROM data_file_delivery_cache_entries
             WHERE id = :cacheEntryId AND project_id = :projectId
               AND file_id = :fileId AND revision_id = :revisionId
               AND source_checksum = :checksum AND deleted = 0
             FOR UPDATE
            """, parameters(record),
            (row, rowNumber) -> row.getLong("id"));
        if (caches.size() != 1) {
            throw sourceInvalid();
        }
    }

    private List<ActiveShare> lockActiveShares(CreateShareRecord record) {
        return jdbcTemplate.query("""
            SELECT id, cache_entry_id
              FROM data_file_share_grants
             WHERE created_by = :createdBy AND project_id = :projectId
               AND file_id = :fileId AND revision_id = :revisionId
               AND state IN ('ACTIVE', 'PENDING_CACHE', 'PREPARATION_FAILED')
               AND deleted = 0
             ORDER BY id
             FOR UPDATE
            """, parameters(record),
            (row, rowNumber) -> new ActiveShare(
                row.getLong("id"), row.getLong("cache_entry_id")
            ));
    }

    private void revokeReplacedShares(List<ActiveShare> replaced) {
        if (replaced.isEmpty()) {
            return;
        }
        List<Long> shareIds = replaced.stream().map(ActiveShare::shareId).toList();
        MapSqlParameterSource ids = new MapSqlParameterSource("shareIds", shareIds);
        jdbcTemplate.update("""
            UPDATE data_file_share_grants
               SET state = 'REVOKED', revoked_at = CURRENT_TIMESTAMP,
                   row_version = row_version + 1
             WHERE id IN (:shareIds)
               AND state IN ('ACTIVE', 'PENDING_CACHE', 'PREPARATION_FAILED')
               AND deleted = 0
            """, ids);
        jdbcTemplate.update("""
            UPDATE data_file_share_access_sessions
               SET state = 'REVOKED', deleted = 1, deleted_at = CURRENT_TIMESTAMP
             WHERE share_grant_id IN (:shareIds) AND deleted = 0
            """, ids);
        jdbcTemplate.update("""
            UPDATE data_file_share_download_sessions
               SET state = 'REVOKED', deleted = 1, deleted_at = CURRENT_TIMESTAMP
             WHERE share_grant_id IN (:shareIds) AND deleted = 0
            """, ids);

        Map<Long, Integer> referencesByCache = new HashMap<>();
        replaced.forEach(share -> referencesByCache.merge(share.cacheEntryId(), 1, Integer::sum));
        referencesByCache.forEach((cacheEntryId, count) -> jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET active_reference_count = GREATEST(active_reference_count - :count, 0),
                   row_version = row_version + 1
             WHERE id = :cacheEntryId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", cacheEntryId)
            .addValue("count", count)));
    }

    @Override
    public List<ShareSnapshot> list(long userId, long projectId, String opaqueFileId) {
        return jdbcTemplate.query(
            SHARE_SELECT + " AND share.project_id = :projectId"
                + " AND share.created_by = :userId AND share.opaque_file_id = :opaqueFileId"
                + " AND share.state IN ('ACTIVE', 'PENDING_CACHE', 'PREPARATION_FAILED')"
                + " AND ((share.state = 'ACTIVE' AND share.expires_at > CURRENT_TIMESTAMP)"
                + " OR (share.state IN ('PENDING_CACHE', 'PREPARATION_FAILED')"
                + " AND share.preparation_deadline_at > CURRENT_TIMESTAMP))"
                + " AND share.used_downloads < share.max_downloads"
                + " ORDER BY share.created_at DESC, share.id DESC LIMIT 8",
            new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("projectId", projectId)
                .addValue("opaqueFileId", opaqueFileId),
            FileShareRepository::mapShare
        );
    }

    @Override
    public Optional<ShareSnapshot> find(long projectId, UUID shareUuid) {
        return one(
            SHARE_SELECT + " AND share.project_id = :projectId AND share.share_uuid = :shareUuid",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("shareUuid", shareUuid.toString())
        );
    }

    @Override
    public Optional<ShareSnapshot> findByPublicTokenDigest(String publicTokenDigest) {
        return one(
            SHARE_SELECT + " AND share.public_token_digest = :publicTokenDigest",
            new MapSqlParameterSource("publicTokenDigest", publicTokenDigest)
        );
    }

    @Override
    @Transactional
    public ShareSnapshot renew(
        long projectId,
        UUID shareUuid,
        Instant now,
        int requestedExpiryDays,
        int maxDownloads
    ) {
        ShareSnapshot before = lock(projectId, shareUuid);
        if ("REVOKED".equals(before.state()) || "SOURCE_INVALID".equals(before.state())) {
            throw shareRevoked();
        }
        if (maxDownloads < before.usedDownloads()) {
            throw downloadsExhausted();
        }
        boolean ready = "READY".equals(before.cacheState());
        String nextState = ready ? "ACTIVE" : before.state();
        Instant activatedAt = ready ? now : before.activatedAt();
        Instant expiresAt = ready ? now.plusSeconds(requestedExpiryDays * 86400L) : null;
        int updated = jdbcTemplate.update("""
            UPDATE data_file_share_grants
               SET expires_at = :expiresAt, activated_at = :activatedAt,
                   requested_expiry_days = :requestedExpiryDays,
                   max_downloads = :maxDownloads,
                   state = :state, row_version = row_version + 1
             WHERE id = :shareId AND row_version >= 0 AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("expiresAt", timestamp(expiresAt))
            .addValue("activatedAt", timestamp(activatedAt))
            .addValue("requestedExpiryDays", requestedExpiryDays)
            .addValue("maxDownloads", maxDownloads)
            .addValue("state", nextState)
            .addValue("shareId", before.id()));
        if (updated != 1) {
            throw shareRevoked();
        }
        jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET protected_until = GREATEST(
                   COALESCE(protected_until, :protectedUntil), :protectedUntil
               ),
                   row_version = row_version + 1
             WHERE id = :cacheEntryId
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", before.cacheEntryId())
            .addValue(
                "protectedUntil",
                Timestamp.from(ready ? expiresAt : before.preparationDeadlineAt())
            ));
        return findById(before.id()).orElseThrow();
    }

    @Override
    @Transactional
    public ShareSnapshot retryPreparation(
        long projectId,
        UUID shareUuid,
        long creatorId,
        Instant now
    ) {
        ShareSnapshot before = lock(projectId, shareUuid);
        if (before.createdBy() != creatorId
            || !"PREPARATION_FAILED".equals(before.state())
            || before.preparationDeadlineAt() == null
            || !before.preparationDeadlineAt().isAfter(now)
            || !"FAILED".equals(before.cacheState())) {
            throw preparationRetryForbidden();
        }
        assertCurrentFile(before);
        List<Long> attempts = jdbcTemplate.query("""
            SELECT id
              FROM data_file_delivery_cache_attempts
             WHERE cache_entry_id = :cacheEntryId
               AND state IN ('PENDING', 'UPLOADING', 'VERIFYING', 'RETRYING')
             FOR UPDATE
            """, new MapSqlParameterSource("cacheEntryId", before.cacheEntryId()),
            (row, number) -> row.getLong("id"));
        if (!attempts.isEmpty()) {
            throw preparationRetryForbidden();
        }
        Integer nextAttempt = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(attempt_no), 0) + 1
              FROM data_file_delivery_cache_attempts
             WHERE cache_entry_id = :cacheEntryId
            """, new MapSqlParameterSource("cacheEntryId", before.cacheEntryId()),
            Integer.class);
        int cacheUpdated = jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET state = 'QUEUED', uploaded_bytes = 0, failure_code = NULL,
                   last_progress_at = :now, row_version = row_version + 1
             WHERE id = :cacheEntryId AND state = 'FAILED' AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", before.cacheEntryId())
            .addValue("now", Timestamp.from(now)));
        if (cacheUpdated != 1) {
            throw preparationRetryForbidden();
        }
        jdbcTemplate.update("""
            INSERT INTO data_file_delivery_cache_attempts (
                cache_entry_id, attempt_no, state
            ) VALUES (:cacheEntryId, :attemptNo, 'PENDING')
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", before.cacheEntryId())
            .addValue("attemptNo", nextAttempt));
        int shareUpdated = jdbcTemplate.update("""
            UPDATE data_file_share_grants
               SET state = 'PENDING_CACHE', row_version = row_version + 1
             WHERE id = :shareId AND state = 'PREPARATION_FAILED'
               AND deleted = 0
            """, new MapSqlParameterSource("shareId", before.id()));
        if (shareUpdated != 1) {
            throw preparationRetryForbidden();
        }
        return findById(before.id()).orElseThrow();
    }

    @Override
    @Transactional
    public List<PreparationExpiry> failExpiredPreparations(Instant now, int limit) {
        if (limit <= 0 || limit > 500) {
            throw new IllegalArgumentException("limit must be between 1 and 500");
        }
        List<ExpiringPreparation> rows = jdbcTemplate.query("""
            SELECT share.id, share.created_by, share.share_uuid, cache.cache_uuid
              FROM data_file_share_grants share
              JOIN data_file_delivery_cache_entries cache
                ON cache.id = share.cache_entry_id
               AND cache.deleted = 0
             WHERE share.state = 'PENDING_CACHE'
               AND share.preparation_deadline_at <= :now
               AND cache.state <> 'READY'
               AND share.deleted = 0
             ORDER BY share.preparation_deadline_at, share.id
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("limit", limit),
            (row, number) -> new ExpiringPreparation(
                row.getLong("id"),
                row.getLong("created_by"),
                UUID.fromString(row.getString("share_uuid")),
                UUID.fromString(row.getString("cache_uuid"))
            ));
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rows.stream().map(ExpiringPreparation::shareId).toList();
        int updated = jdbcTemplate.update("""
            UPDATE data_file_share_grants
               SET state = 'PREPARATION_FAILED', row_version = row_version + 1
             WHERE id IN (:shareIds)
               AND state = 'PENDING_CACHE'
               AND preparation_deadline_at <= :now
               AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("shareIds", ids)
            .addValue("now", Timestamp.from(now)));
        if (updated != rows.size()) {
            throw preparationRetryForbidden();
        }
        return rows.stream()
            .map(row -> new PreparationExpiry(
                row.creatorId(), row.shareUuid(), row.cacheUuid()
            ))
            .toList();
    }

    @Override
    @Transactional
    public ShareSnapshot revoke(long projectId, UUID shareUuid) {
        ShareSnapshot before = lock(projectId, shareUuid);
        if (!"REVOKED".equals(before.state())) {
            jdbcTemplate.update("""
                UPDATE data_file_share_grants
                   SET state = 'REVOKED', revoked_at = CURRENT_TIMESTAMP,
                       row_version = row_version + 1
                 WHERE id = :shareId AND deleted = 0
                """, new MapSqlParameterSource("shareId", before.id()));
            jdbcTemplate.update("""
                UPDATE data_file_delivery_cache_entries
                   SET active_reference_count = GREATEST(active_reference_count - 1, 0),
                       row_version = row_version + 1
                 WHERE id = :cacheEntryId
                """, new MapSqlParameterSource("cacheEntryId", before.cacheEntryId()));
            jdbcTemplate.update("""
                UPDATE data_file_share_access_sessions
                   SET state = 'REVOKED', deleted = 1, deleted_at = CURRENT_TIMESTAMP
                 WHERE share_grant_id = :shareId AND deleted = 0
                """, new MapSqlParameterSource("shareId", before.id()));
            jdbcTemplate.update("""
                UPDATE data_file_share_download_sessions
                   SET state = 'REVOKED', deleted = 1, deleted_at = CURRENT_TIMESTAMP
                 WHERE share_grant_id = :shareId AND deleted = 0
                """, new MapSqlParameterSource("shareId", before.id()));
        }
        return findById(before.id()).orElseThrow();
    }

    @Override
    @Transactional
    public CodeRisk recordCodeFailure(long shareId, String fingerprintDigest, Instant blockedUntil) {
        jdbcTemplate.update("""
            INSERT INTO data_file_share_code_attempts (
                share_grant_id, recipient_fingerprint_digest,
                failed_attempts, blocked_until, last_failed_at
            ) VALUES (:shareId, :fingerprintDigest, 1, NULL, CURRENT_TIMESTAMP)
            ON DUPLICATE KEY UPDATE
                blocked_until = CASE
                    WHEN failed_attempts + 1 >= 5 THEN :blockedUntil
                    ELSE blocked_until
                END,
                failed_attempts = failed_attempts + 1,
                last_failed_at = CURRENT_TIMESTAMP,
                row_version = row_version + 1,
                deleted = 0,
                deleted_at = NULL
            """, new MapSqlParameterSource()
            .addValue("shareId", shareId)
            .addValue("fingerprintDigest", fingerprintDigest)
            .addValue("blockedUntil", Timestamp.from(blockedUntil)));
        return codeRisk(shareId, fingerprintDigest).orElseThrow();
    }

    @Override
    public Optional<CodeRisk> codeRisk(long shareId, String fingerprintDigest) {
        List<CodeRisk> rows = jdbcTemplate.query("""
            SELECT failed_attempts, blocked_until
              FROM data_file_share_code_attempts
             WHERE share_grant_id = :shareId
               AND recipient_fingerprint_digest = :fingerprintDigest
               AND deleted = 0
             LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("shareId", shareId)
            .addValue("fingerprintDigest", fingerprintDigest),
            (row, rowNumber) -> new CodeRisk(
                row.getInt("failed_attempts"),
                nullableInstant(row, "blocked_until")
            ));
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    @Override
    public void clearCodeFailures(long shareId, String fingerprintDigest) {
        jdbcTemplate.update("""
            UPDATE data_file_share_code_attempts
               SET failed_attempts = 0, blocked_until = NULL,
                   row_version = row_version + 1
             WHERE share_grant_id = :shareId
               AND recipient_fingerprint_digest = :fingerprintDigest
               AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("shareId", shareId)
            .addValue("fingerprintDigest", fingerprintDigest));
    }

    @Override
    public AccessSession createAccessSession(
        long shareId,
        String sessionDigest,
        String fingerprintDigest,
        Instant expiresAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_share_access_sessions (
                share_grant_id, session_digest, recipient_fingerprint_digest,
                expires_at, state
            ) VALUES (
                :shareId, :sessionDigest, :fingerprintDigest, :expiresAt, 'VERIFIED'
            )
            """, new MapSqlParameterSource()
            .addValue("shareId", shareId)
            .addValue("sessionDigest", sessionDigest)
            .addValue("fingerprintDigest", fingerprintDigest)
            .addValue("expiresAt", Timestamp.from(expiresAt)),
            keyHolder, new String[] {"id"});
        return new AccessSession(
            Objects.requireNonNull(keyHolder.getKey(), "access session id").longValue(),
            expiresAt
        );
    }

    @Override
    public Optional<AccessSession> findAccessSession(
        long shareId,
        String sessionDigest,
        String fingerprintDigest,
        Instant now
    ) {
        List<AccessSession> rows = jdbcTemplate.query("""
            SELECT id, expires_at
              FROM data_file_share_access_sessions
             WHERE share_grant_id = :shareId
               AND session_digest = :sessionDigest
               AND recipient_fingerprint_digest = :fingerprintDigest
               AND state = 'VERIFIED' AND deleted = 0
               AND expires_at > :now
             LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("shareId", shareId)
            .addValue("sessionDigest", sessionDigest)
            .addValue("fingerprintDigest", fingerprintDigest)
            .addValue("now", Timestamp.from(now)),
            (row, rowNumber) -> new AccessSession(
                row.getLong("id"), row.getTimestamp("expires_at").toInstant()
            ));
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    @Override
    @Transactional
    public DownloadReservation issueDownload(
        long shareId,
        long accessSessionId,
        String downloadSessionDigest,
        String countKeyDigest,
        String signedUrlEnvelope,
        Instant expiresAt,
        Instant now
    ) {
        List<DownloadState> states = jdbcTemplate.query("""
            SELECT state, expires_at, max_downloads, used_downloads, cache_entry_id
              FROM data_file_share_grants
             WHERE id = :shareId AND deleted = 0
             FOR UPDATE
            """, new MapSqlParameterSource("shareId", shareId),
            (row, rowNumber) -> new DownloadState(
                row.getString("state"), row.getTimestamp("expires_at").toInstant(),
                row.getInt("max_downloads"), row.getInt("used_downloads"),
                row.getLong("cache_entry_id")
            ));
        if (states.size() != 1) {
            throw shareRevoked();
        }
        DownloadState state = states.getFirst();
        if (!state.expiresAt().isAfter(now)) {
            throw shareExpired();
        }
        if (!"ACTIVE".equals(state.state()) && !"EXHAUSTED".equals(state.state())) {
            throw shareRevoked();
        }
        List<DownloadReservation> existing = jdbcTemplate.query("""
            SELECT session.signed_url_envelope, session.expires_at,
                   share.cache_entry_id, share.max_downloads, share.used_downloads
              FROM data_file_share_download_sessions session
              JOIN data_file_share_grants share ON share.id = session.share_grant_id
             WHERE session.share_grant_id = :shareId
               AND session.access_session_id = :accessSessionId
               AND session.count_key_digest = :countKeyDigest
               AND session.state = 'ACTIVE' AND session.deleted = 0
             FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("shareId", shareId)
            .addValue("accessSessionId", accessSessionId)
            .addValue("countKeyDigest", countKeyDigest),
            (row, rowNumber) -> new DownloadReservation(
                row.getLong("cache_entry_id"), false,
                Math.max(row.getInt("max_downloads") - row.getInt("used_downloads"), 0),
                row.getString("signed_url_envelope"),
                row.getTimestamp("expires_at").toInstant()
            ));
        if (existing.size() == 1) {
            DownloadReservation reservation = existing.getFirst();
            if (!reservation.expiresAt().isAfter(now)
                || reservation.signedUrlEnvelope() == null
                || reservation.signedUrlEnvelope().isBlank()) {
                throw downloadSessionInvalid();
            }
            return reservation;
        }
        if (!existing.isEmpty()) {
            throw downloadSessionInvalid();
        }
        if ("EXHAUSTED".equals(state.state())) {
            throw downloadsExhausted();
        }
        List<Integer> validAccess = jdbcTemplate.query("""
            SELECT 1
              FROM data_file_share_access_sessions
             WHERE id = :accessSessionId AND share_grant_id = :shareId
               AND state = 'VERIFIED' AND expires_at > :now AND deleted = 0
             FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("accessSessionId", accessSessionId)
            .addValue("shareId", shareId)
            .addValue("now", Timestamp.from(now)),
            (row, rowNumber) -> 1);
        if (validAccess.size() != 1) {
            throw downloadSessionInvalid();
        }
        if (state.usedDownloads() >= state.maxDownloads()) {
            throw downloadsExhausted();
        }
        jdbcTemplate.update("""
            INSERT INTO data_file_share_download_sessions (
                share_grant_id, access_session_id, download_session_digest,
                count_key_digest, counted_download, counted_at,
                signed_url_envelope, issuance_mode, expires_at, state
            ) VALUES (
                :shareId, :accessSessionId, :downloadSessionDigest,
                :countKeyDigest, 1, :now, :signedUrlEnvelope,
                'SIGNED_URL_ISSUED', :expiresAt, 'ACTIVE'
            )
            """, new MapSqlParameterSource()
            .addValue("shareId", shareId)
            .addValue("accessSessionId", accessSessionId)
            .addValue("downloadSessionDigest", downloadSessionDigest)
            .addValue("countKeyDigest", countKeyDigest)
            .addValue("signedUrlEnvelope", signedUrlEnvelope)
            .addValue("now", Timestamp.from(now))
            .addValue("expiresAt", Timestamp.from(expiresAt)));
        jdbcTemplate.update("""
            UPDATE data_file_share_grants
               SET used_downloads = used_downloads + 1,
                   state = CASE WHEN used_downloads + 1 >= max_downloads
                                THEN 'EXHAUSTED' ELSE state END,
                   row_version = row_version + 1
             WHERE id = :shareId
            """, new MapSqlParameterSource("shareId", shareId));
        int remaining = Math.max(
            state.maxDownloads() - state.usedDownloads() - 1,
            0
        );
        return new DownloadReservation(
            state.cacheEntryId(), true, remaining, signedUrlEnvelope, expiresAt
        );
    }

    @Override
    @Transactional
    public DownloadIssue recordSuccessfulDownload(
        String downloadSessionDigest,
        String recipientFingerprintDigest,
        long successfulBytes,
        Instant now
    ) {
        if (successfulBytes <= 0L) {
            throw new IllegalArgumentException("successfulBytes must be positive");
        }
        List<DownloadSuccessState> sessions = jdbcTemplate.query("""
            SELECT session.id, session.share_grant_id, share.cache_entry_id,
                   session.counted_download,
                   session.expires_at, share.max_downloads, share.used_downloads,
                   share.state
              FROM data_file_share_download_sessions session
              JOIN data_file_share_grants share ON share.id = session.share_grant_id
              JOIN data_file_share_access_sessions access
                ON access.id = session.access_session_id
               AND access.share_grant_id = session.share_grant_id
             WHERE session.download_session_digest = :digest
               AND access.recipient_fingerprint_digest = :fingerprintDigest
               AND access.state = 'VERIFIED' AND access.deleted = 0
               AND session.deleted = 0 AND share.deleted = 0
             FOR UPDATE
            """, new MapSqlParameterSource()
                .addValue("digest", downloadSessionDigest)
                .addValue("fingerprintDigest", recipientFingerprintDigest),
            (row, number) -> new DownloadSuccessState(
                row.getLong("id"), row.getLong("share_grant_id"),
                row.getLong("cache_entry_id"),
                row.getBoolean("counted_download"),
                row.getTimestamp("expires_at").toInstant(),
                row.getInt("max_downloads"), row.getInt("used_downloads"),
                row.getString("state")
            ));
        if (sessions.size() != 1) {
            throw shareRevoked();
        }
        DownloadSuccessState session = sessions.getFirst();
        if (!session.expiresAt().isAfter(now)) {
            throw shareExpired();
        }
        boolean newlyCounted = !session.counted();
        if (newlyCounted) {
            if (!"ACTIVE".equals(session.shareState())
                || session.usedDownloads() >= session.maxDownloads()) {
                throw downloadsExhausted();
            }
            jdbcTemplate.update("""
                UPDATE data_file_share_grants
                   SET state = CASE WHEN used_downloads + 1 >= max_downloads
                                    THEN 'EXHAUSTED' ELSE state END,
                       used_downloads = used_downloads + 1,
                       row_version = row_version + 1
                 WHERE id = :shareId
                """, new MapSqlParameterSource("shareId", session.shareId()));
        }
        jdbcTemplate.update("""
            UPDATE data_file_share_download_sessions
               SET counted_download = 1,
                   counted_at = COALESCE(counted_at, :now),
                   successful_bytes = successful_bytes + :bytes,
                   last_successful_range_at = :now,
                   state = 'COMPLETED'
             WHERE id = :sessionId
            """, new MapSqlParameterSource()
            .addValue("sessionId", session.sessionId())
            .addValue("bytes", successfulBytes)
            .addValue("now", Timestamp.from(now)));
        int remaining = session.maxDownloads() - session.usedDownloads()
            - (newlyCounted ? 1 : 0);
        return new DownloadIssue(
            session.cacheEntryId(), newlyCounted, Math.max(remaining, 0)
        );
    }

    @Override
    @Transactional
    public void activatePending(long cacheEntryId, Instant activatedAt) {
        jdbcTemplate.update("""
            UPDATE data_file_share_grants
               SET state = 'PREPARATION_FAILED', row_version = row_version + 1
             WHERE cache_entry_id = :cacheEntryId
               AND state = 'PENDING_CACHE' AND deleted = 0
               AND preparation_deadline_at <= :activatedAt
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", cacheEntryId)
            .addValue("activatedAt", Timestamp.from(activatedAt)));
        jdbcTemplate.update("""
            UPDATE data_file_share_grants
               SET state = 'ACTIVE', activated_at = :activatedAt,
                   expires_at = DATE_ADD(:activatedAt, INTERVAL requested_expiry_days DAY),
                   row_version = row_version + 1
             WHERE cache_entry_id = :cacheEntryId
               AND state = 'PENDING_CACHE' AND deleted = 0
               AND preparation_deadline_at > :activatedAt
               AND used_downloads < max_downloads
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", cacheEntryId)
            .addValue("activatedAt", Timestamp.from(activatedAt)));
    }

    @Override
    @Transactional
    public void failPending(long cacheEntryId, boolean sourceInvalid) {
        Integer affected = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM data_file_share_grants
             WHERE cache_entry_id = :cacheEntryId
               AND state = 'PENDING_CACHE' AND deleted = 0
            """, new MapSqlParameterSource("cacheEntryId", cacheEntryId), Integer.class);
        if (affected == null || affected == 0) {
            return;
        }
        jdbcTemplate.update("""
            UPDATE data_file_share_grants
               SET state = :state, row_version = row_version + 1
             WHERE cache_entry_id = :cacheEntryId
               AND state = 'PENDING_CACHE' AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", cacheEntryId)
            .addValue("state", sourceInvalid ? "SOURCE_INVALID" : "PREPARATION_FAILED"));
        if (sourceInvalid) {
            jdbcTemplate.update("""
                UPDATE data_file_delivery_cache_entries
                   SET active_reference_count = GREATEST(active_reference_count - :affected, 0),
                       row_version = row_version + 1
                 WHERE id = :cacheEntryId
                """, new MapSqlParameterSource()
                .addValue("cacheEntryId", cacheEntryId)
                .addValue("affected", affected));
        }
    }

    private void assertCurrentFile(ShareSnapshot share) {
        List<Long> files = jdbcTemplate.query("""
            SELECT id
              FROM data_file_resources
             WHERE id = :fileId AND project_id = :projectId
               AND current_revision_id = :revisionId AND deleted = 0
             FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("fileId", share.fileId())
            .addValue("projectId", share.projectId())
            .addValue("revisionId", share.revisionId()),
            (row, number) -> row.getLong("id"));
        if (files.size() != 1) {
            throw sourceInvalid();
        }
    }

    private ShareSnapshot lock(long projectId, UUID shareUuid) {
        return one(
            SHARE_SELECT + " AND share.project_id = :projectId"
                + " AND share.share_uuid = :shareUuid FOR UPDATE",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("shareUuid", shareUuid.toString())
        ).orElseThrow(FileShareRepository::shareRevoked);
    }

    private Optional<ShareSnapshot> findById(long id) {
        return one(
            SHARE_SELECT + " AND share.id = :shareId",
            new MapSqlParameterSource("shareId", id)
        );
    }

    private Optional<ShareSnapshot> one(String sql, MapSqlParameterSource parameters) {
        List<ShareSnapshot> rows = jdbcTemplate.query(sql, parameters, FileShareRepository::mapShare);
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    private static ShareSnapshot mapShare(ResultSet row, int rowNumber) throws SQLException {
        return new ShareSnapshot(
            row.getLong("id"), UUID.fromString(row.getString("share_uuid")),
            row.getLong("cache_entry_id"), row.getLong("project_id"),
            row.getLong("file_id"), row.getLong("revision_id"),
            row.getString("source_checksum"), row.getString("opaque_file_id"),
            row.getString("opaque_revision_id"), row.getLong("created_by"),
            row.getString("file_name"), row.getLong("size_bytes"),
            row.getString("mime_type"), nullableInstant(row, "expires_at"),
            row.getInt("max_downloads"), row.getInt("used_downloads"),
            row.getString("state"), row.getString("cache_state"),
            row.getString("provider_object_ref"), row.getString("extract_code_digest"),
            row.getString("extract_code_ciphertext"), row.getString("extract_code_nonce"),
            row.getString("extract_code_key_version"),
            row.getTimestamp("created_at").toInstant(),
            row.getInt("requested_expiry_days"),
            nullableInstant(row, "preparation_deadline_at"),
            nullableInstant(row, "activated_at"),
            row.getLong("cache_uploaded_bytes"),
            nullableInstant(row, "cache_last_progress_at")
        );
    }

    private static MapSqlParameterSource parameters(CreateShareRecord record) {
        return new MapSqlParameterSource()
            .addValue("shareUuid", record.shareUuid().toString())
            .addValue("publicTokenDigest", record.publicTokenDigest())
            .addValue("extractCodeDigest", record.extractCodeDigest())
            .addValue("extractCodeCiphertext", record.extractCodeCiphertext())
            .addValue("extractCodeNonce", record.extractCodeNonce())
            .addValue("extractCodeKeyVersion", record.extractCodeKeyVersion())
            .addValue("cacheEntryId", record.cacheEntryId())
            .addValue("projectId", record.projectId())
            .addValue("fileId", record.fileId())
            .addValue("revisionId", record.revisionId())
            .addValue("checksum", record.checksum())
            .addValue("opaqueFileId", record.opaqueFileId())
            .addValue("opaqueRevisionId", record.opaqueRevisionId())
            .addValue("createdBy", record.createdBy())
            .addValue("sourceClient", record.sourceClient())
            .addValue("fileName", record.fileName())
            .addValue("sizeBytes", record.sizeBytes())
            .addValue("mimeType", record.mimeType())
            .addValue("expiresAt", timestamp(record.expiresAt()))
            .addValue("requestedExpiryDays", record.requestedExpiryDays())
            .addValue(
                "preparationDeadlineAt",
                Timestamp.from(record.preparationDeadlineAt())
            )
            .addValue("activatedAt", timestamp(record.activatedAt()))
            .addValue("maxDownloads", record.maxDownloads())
            .addValue("state", record.state());
    }

    private static Instant nullableInstant(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static Instant protectionUntil(CreateShareRecord record) {
        return record.expiresAt() == null
            ? record.preparationDeadlineAt()
            : record.expiresAt();
    }

    private static BusinessException sourceInvalid() {
        return new BusinessException(
            "SHARE_SOURCE_INVALID", "固定文件版本已失效。", HttpStatus.CONFLICT
        );
    }

    private static BusinessException shareRevoked() {
        return new BusinessException("SHARE_REVOKED", "分享已撤销。", HttpStatus.GONE);
    }

    private static BusinessException shareExpired() {
        return new BusinessException("SHARE_EXPIRED", "分享已过期。", HttpStatus.GONE);
    }

    private static BusinessException downloadSessionInvalid() {
        return new BusinessException(
            "SHARE_DOWNLOAD_SESSION_INVALID", "下载会话已失效。", HttpStatus.GONE
        );
    }

    private static BusinessException downloadsExhausted() {
        return new BusinessException(
            "SHARE_DOWNLOADS_EXHAUSTED", "分享下载次数已用完。", HttpStatus.GONE
        );
    }

    private static BusinessException preparationRetryForbidden() {
        return new BusinessException(
            "FILE_DELIVERY_PREPARATION_RETRY_FORBIDDEN",
            "当前分享准备状态不能重试。",
            HttpStatus.CONFLICT
        );
    }

    private record ActiveShare(long shareId, long cacheEntryId) {
    }

    private record ExpiringPreparation(
        long shareId,
        long creatorId,
        UUID shareUuid,
        UUID cacheUuid
    ) {
    }

    private record DownloadState(
        String state,
        Instant expiresAt,
        int maxDownloads,
        int usedDownloads,
        long cacheEntryId
    ) {
    }

    private record DownloadSuccessState(
        long sessionId,
        long shareId,
        long cacheEntryId,
        boolean counted,
        Instant expiresAt,
        int maxDownloads,
        int usedDownloads,
        String shareState
    ) {
    }
}
