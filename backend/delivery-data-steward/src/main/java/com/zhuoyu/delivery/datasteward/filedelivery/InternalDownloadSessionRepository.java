package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class InternalDownloadSessionRepository implements InternalDownloadSessionStore {

    private final NamedParameterJdbcTemplate jdbc;

    InternalDownloadSessionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    @Transactional
    public Reservation issue(IssueCommand command) {
        MapSqlParameterSource parameters = parameters(command);
        List<Integer> cache = jdbc.query("""
            SELECT 1
              FROM data_file_delivery_cache_entries
             WHERE id = :cacheEntryId AND project_id = :projectId
               AND file_id = :fileId AND revision_id = :revisionId
               AND source_revision_object_id = :revisionObjectId
               AND source_object_version_id = :objectVersionId
               AND source_checksum = :checksum
               AND state IN ('READY', 'EVICTABLE')
               AND provider_object_ref IS NOT NULL AND deleted = 0
             FOR UPDATE
            """, parameters, (row, rowNumber) -> 1);
        if (cache.size() != 1) {
            throw invalidSession();
        }
        List<Reservation> existing = jdbc.query("""
            SELECT cache_entry_id, session_digest, signed_url_envelope, expires_at
              FROM data_file_delivery_internal_download_sessions
             WHERE project_id = :projectId AND file_id = :fileId
               AND revision_id = :revisionId AND user_id = :userId
               AND source_client = :sourceClient
               AND idempotency_key_digest = :idempotencyKeyDigest
               AND state = 'ACTIVE' AND deleted = 0
             FOR UPDATE
            """, parameters, (row, rowNumber) -> new Reservation(
                row.getLong("cache_entry_id"), row.getString("session_digest"),
                row.getString("signed_url_envelope"),
                row.getTimestamp("expires_at").toInstant(), false
            ));
        if (existing.size() == 1) {
            Reservation reservation = existing.getFirst();
            if (reservation.cacheEntryId() != command.cacheEntryId()
                || !reservation.expiresAt().isAfter(command.now())
                || reservation.signedUrlEnvelope() == null
                || reservation.signedUrlEnvelope().isBlank()) {
                throw invalidSession();
            }
            return reservation;
        }
        if (!existing.isEmpty()) {
            throw invalidSession();
        }
        jdbc.update("""
            INSERT INTO data_file_delivery_internal_download_sessions (
                session_digest, cache_entry_id, project_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id, source_checksum,
                user_id, source_client, idempotency_key_digest,
                signed_url_envelope, expires_at, state
            ) VALUES (
                :sessionDigest, :cacheEntryId, :projectId, :fileId, :revisionId,
                :revisionObjectId, :objectVersionId, :checksum,
                :userId, :sourceClient, :idempotencyKeyDigest,
                :signedUrlEnvelope, :expiresAt, 'ACTIVE'
            )
            """, parameters);
        return new Reservation(
            command.cacheEntryId(), command.sessionDigest(), command.signedUrlEnvelope(),
            command.expiresAt(), true
        );
    }

    private static MapSqlParameterSource parameters(IssueCommand command) {
        return new MapSqlParameterSource()
            .addValue("cacheEntryId", command.cacheEntryId())
            .addValue("projectId", command.projectId())
            .addValue("fileId", command.fileId())
            .addValue("revisionId", command.revisionId())
            .addValue("revisionObjectId", command.revisionObjectId())
            .addValue("objectVersionId", command.objectVersionId())
            .addValue("checksum", command.checksum())
            .addValue("userId", command.userId())
            .addValue("sourceClient", command.sourceClient())
            .addValue("idempotencyKeyDigest", command.idempotencyKeyDigest())
            .addValue("sessionDigest", command.sessionDigest())
            .addValue("signedUrlEnvelope", command.signedUrlEnvelope())
            .addValue("expiresAt", Timestamp.from(command.expiresAt()));
    }

    private static BusinessException invalidSession() {
        return new BusinessException(
            "FILE_DELIVERY_DOWNLOAD_SESSION_INVALID",
            "高速下载会话已失效，请重新发起下载。",
            HttpStatus.CONFLICT
        );
    }
}
