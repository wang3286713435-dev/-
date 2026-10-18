package com.zhuoyu.delivery.visualization.share;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class ModelShareRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ModelShareRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ShareRecord> findActiveByTargetForUpdate(String targetFingerprint) {
        return jdbcTemplate.query("""
            SELECT * FROM visualization_model_shares
            WHERE active_target_fingerprint = :targetFingerprint
            LIMIT 1 FOR UPDATE
            """, new MapSqlParameterSource("targetFingerprint", targetFingerprint),
            ModelShareRepository::mapShare).stream().findFirst();
    }

    public Optional<ShareRecord> findActiveByTarget(String targetFingerprint) {
        return jdbcTemplate.query("""
            SELECT * FROM visualization_model_shares
            WHERE active_target_fingerprint = :targetFingerprint
            LIMIT 1
            """, new MapSqlParameterSource("targetFingerprint", targetFingerprint),
            ModelShareRepository::mapShare).stream().findFirst();
    }

    public Optional<ShareRecord> findByPublicId(String publicId) {
        return jdbcTemplate.query("""
            SELECT * FROM visualization_model_shares
            WHERE public_id = :publicId
            LIMIT 1
            """, new MapSqlParameterSource("publicId", publicId),
            ModelShareRepository::mapShare).stream().findFirst();
    }

    public Optional<ShareRecord> findByUuid(Long projectId, String shareUuid) {
        return jdbcTemplate.query("""
            SELECT * FROM visualization_model_shares
            WHERE project_id = :projectId AND share_uuid = :shareUuid
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("shareUuid", shareUuid), ModelShareRepository::mapShare)
            .stream().findFirst();
    }

    public ShareRecord insertShare(
        String shareUuid,
        String publicId,
        String secretHash,
        ModelShareTargetResolver.ReadyTarget target,
        Long createdBy,
        long creatorAuthVersion,
        Instant expiresAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_model_shares (
                share_uuid, public_id, secret_hash,
                project_id, file_id, revision_id, source_object_version_id, source_checksum,
                target_type, target_id, provider, target_fingerprint,
                display_name, version_label, status,
                created_by, creator_auth_version, expires_at
            ) VALUES (
                :shareUuid, :publicId, :secretHash,
                :projectId, :fileId, :revisionId, :sourceObjectVersionId, :sourceChecksum,
                :targetType, :targetId, :provider, :targetFingerprint,
                :displayName, :versionLabel, 'ACTIVE',
                :createdBy, :creatorAuthVersion, :expiresAt
            )
            """, targetParameters(target)
            .addValue("shareUuid", shareUuid)
            .addValue("publicId", publicId)
            .addValue("secretHash", secretHash)
            .addValue("createdBy", createdBy)
            .addValue("creatorAuthVersion", creatorAuthVersion)
            .addValue("expiresAt", Timestamp.from(expiresAt)), keyHolder);
        Long id = Objects.requireNonNull(keyHolder.getKey()).longValue();
        return requireById(id);
    }

    public ShareRecord rotateActiveShare(
        ShareRecord current,
        String secretHash,
        Long createdBy,
        long creatorAuthVersion,
        Instant expiresAt
    ) {
        int updated = jdbcTemplate.update("""
            UPDATE visualization_model_shares
            SET secret_hash = :secretHash,
                created_by = :createdBy,
                creator_auth_version = :creatorAuthVersion,
                expires_at = :expiresAt,
                access_count = 0,
                last_accessed_at = NULL,
                row_version = row_version + 1
            WHERE id = :id AND status = 'ACTIVE' AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("id", current.id())
            .addValue("rowVersion", current.rowVersion())
            .addValue("secretHash", secretHash)
            .addValue("createdBy", createdBy)
            .addValue("creatorAuthVersion", creatorAuthVersion)
            .addValue("expiresAt", Timestamp.from(expiresAt)));
        if (updated != 1) {
            throw new IllegalStateException("active model share changed concurrently");
        }
        revokeSessions(current.id());
        return requireById(current.id());
    }

    public boolean revoke(Long shareId, Long revokedBy, String reason) {
        int updated = jdbcTemplate.update("""
            UPDATE visualization_model_shares
            SET status = 'REVOKED', revoked_at = CURRENT_TIMESTAMP,
                revoked_by = :revokedBy, revoke_reason = :reason,
                row_version = row_version + 1
            WHERE id = :shareId AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("shareId", shareId)
            .addValue("revokedBy", revokedBy)
            .addValue("reason", reason));
        if (updated == 1) {
            revokeSessions(shareId);
        }
        return updated == 1;
    }

    public void expire(Long shareId) {
        jdbcTemplate.update("""
            UPDATE visualization_model_shares
            SET status = 'EXPIRED', row_version = row_version + 1
            WHERE id = :shareId AND status = 'ACTIVE'
            """, new MapSqlParameterSource("shareId", shareId));
        revokeSessions(shareId);
    }

    public SessionRecord insertSession(Long shareId, String sessionHash, Instant expiresAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_model_share_sessions (
                session_hash, share_id, status, expires_at
            ) VALUES (:sessionHash, :shareId, 'ACTIVE', :expiresAt)
            """, new MapSqlParameterSource()
            .addValue("sessionHash", sessionHash)
            .addValue("shareId", shareId)
            .addValue("expiresAt", Timestamp.from(expiresAt)), keyHolder);
        return new SessionRecord(
            Objects.requireNonNull(keyHolder.getKey()).longValue(),
            shareId, "ACTIVE", expiresAt
        );
    }

    public Optional<SessionShareRecord> findBySessionHash(String sessionHash) {
        return jdbcTemplate.query("""
            SELECT session.id AS session_id,
                   session.status AS session_status,
                   session.expires_at AS session_expires_at,
                   share.*
            FROM visualization_model_share_sessions session
            JOIN visualization_model_shares share ON share.id = session.share_id
            WHERE session.session_hash = :sessionHash
            LIMIT 1
            """, new MapSqlParameterSource("sessionHash", sessionHash), (rs, rowNum) ->
            new SessionShareRecord(
                rs.getLong("session_id"), rs.getString("session_status"),
                instant(rs, "session_expires_at"), mapShare(rs, rowNum)
            )).stream().findFirst();
    }

    public void expireSession(Long sessionId) {
        jdbcTemplate.update("""
            UPDATE visualization_model_share_sessions
            SET status = 'EXPIRED'
            WHERE id = :sessionId AND status = 'ACTIVE'
            """, new MapSqlParameterSource("sessionId", sessionId));
    }

    public void touchSessionAndShare(Long sessionId, Long shareId) {
        jdbcTemplate.update("""
            UPDATE visualization_model_share_sessions
            SET access_count = access_count + 1, last_accessed_at = CURRENT_TIMESTAMP
            WHERE id = :sessionId AND status = 'ACTIVE'
            """, new MapSqlParameterSource("sessionId", sessionId));
        jdbcTemplate.update("""
            UPDATE visualization_model_shares
            SET access_count = access_count + 1, last_accessed_at = CURRENT_TIMESTAMP
            WHERE id = :shareId AND status = 'ACTIVE'
            """, new MapSqlParameterSource("shareId", shareId));
    }

    public Optional<CreatorState> findCreatorState(Long userId) {
        return jdbcTemplate.query("""
            SELECT id, status, account_type, auth_version
            FROM core_users
            WHERE id = :userId AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("userId", userId), (rs, rowNum) ->
            new CreatorState(
                rs.getLong("id"), rs.getString("status"), rs.getString("account_type"),
                rs.getLong("auth_version")
            )).stream().findFirst();
    }

    private ShareRecord requireById(Long id) {
        return jdbcTemplate.query("""
            SELECT * FROM visualization_model_shares WHERE id = :id
            """, new MapSqlParameterSource("id", id), ModelShareRepository::mapShare)
            .stream().findFirst().orElseThrow();
    }

    private void revokeSessions(Long shareId) {
        jdbcTemplate.update("""
            UPDATE visualization_model_share_sessions
            SET status = 'REVOKED'
            WHERE share_id = :shareId AND status = 'ACTIVE'
            """, new MapSqlParameterSource("shareId", shareId));
    }

    private MapSqlParameterSource targetParameters(ModelShareTargetResolver.ReadyTarget target) {
        return new MapSqlParameterSource()
            .addValue("projectId", target.projectId())
            .addValue("fileId", target.fileId())
            .addValue("revisionId", target.revisionId())
            .addValue("sourceObjectVersionId", target.sourceObjectVersionId())
            .addValue("sourceChecksum", target.sourceChecksum())
            .addValue("targetType", target.targetType())
            .addValue("targetId", target.targetId())
            .addValue("provider", target.provider())
            .addValue("targetFingerprint", target.targetFingerprint())
            .addValue("displayName", target.displayName())
            .addValue("versionLabel", target.versionLabel());
    }

    private static ShareRecord mapShare(ResultSet rs, int rowNum) throws SQLException {
        return new ShareRecord(
            rs.getLong("id"), rs.getString("share_uuid"), rs.getString("public_id"),
            rs.getString("secret_hash"), rs.getLong("project_id"), rs.getLong("file_id"),
            nullableLong(rs, "revision_id"), rs.getLong("source_object_version_id"),
            rs.getString("source_checksum"), rs.getString("target_type"),
            rs.getLong("target_id"), rs.getString("provider"),
            rs.getString("target_fingerprint"), rs.getString("display_name"),
            rs.getString("version_label"), rs.getString("status"), rs.getLong("created_by"),
            rs.getLong("creator_auth_version"), instant(rs, "expires_at"),
            rs.getLong("row_version")
        );
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    public record ShareRecord(
        Long id,
        String shareUuid,
        String publicId,
        String secretHash,
        Long projectId,
        Long fileId,
        Long revisionId,
        Long sourceObjectVersionId,
        String sourceChecksum,
        String targetType,
        Long targetId,
        String provider,
        String targetFingerprint,
        String displayName,
        String versionLabel,
        String status,
        Long createdBy,
        long creatorAuthVersion,
        Instant expiresAt,
        long rowVersion
    ) {
    }

    public record SessionRecord(Long id, Long shareId, String status, Instant expiresAt) {
    }

    public record SessionShareRecord(
        Long sessionId,
        String sessionStatus,
        Instant sessionExpiresAt,
        ShareRecord share
    ) {
    }

    public record CreatorState(Long userId, String status, String accountType, long authVersion) {
    }
}
