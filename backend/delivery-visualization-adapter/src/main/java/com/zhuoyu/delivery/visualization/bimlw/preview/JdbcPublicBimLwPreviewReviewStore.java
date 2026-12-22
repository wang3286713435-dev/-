package com.zhuoyu.delivery.visualization.bimlw.preview;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcPublicBimLwPreviewReviewStore implements PublicBimLwPreviewReviewStore {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcPublicBimLwPreviewReviewStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<GuestAccountRecord> findGuestAccountByUsername(String username) {
        String sql = """
            SELECT id, username, display_name, password_algorithm, password_salt,
                   password_hash, pbkdf2_iterations, enabled
            FROM visualization_bim_lw_public_review_accounts
            WHERE username = :username
            """;
        List<GuestAccountRecord> rows = jdbc.query(
            sql,
            new MapSqlParameterSource("username", username),
            (rs, rowNum) -> new GuestAccountRecord(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("password_algorithm"),
                rs.getString("password_salt"),
                rs.getString("password_hash"),
                rs.getObject("pbkdf2_iterations") == null ? null : rs.getInt("pbkdf2_iterations"),
                rs.getBoolean("enabled")
            )
        );
        return rows.stream().findFirst();
    }

    @Override
    public void insertSession(ReviewSessionRecord session) {
        String sql = """
            INSERT INTO visualization_bim_lw_public_review_sessions (
                session_token_hash, account_source, account_ref, username, display_name, expires_at
            ) VALUES (
                :tokenHash, :accountSource, :accountRef, :username, :displayName, :expiresAt
            )
            """;
        jdbc.update(sql, new MapSqlParameterSource()
            .addValue("tokenHash", session.sessionTokenHash())
            .addValue("accountSource", session.accountSource())
            .addValue("accountRef", session.accountRef())
            .addValue("username", session.username())
            .addValue("displayName", session.displayName())
            .addValue("expiresAt", Timestamp.from(session.expiresAt())));
    }

    @Override
    public Optional<ReviewSessionRecord> findActiveSession(String sessionTokenHash, Instant now) {
        String sql = """
            SELECT session_token_hash, account_source, account_ref, username, display_name, expires_at
            FROM visualization_bim_lw_public_review_sessions
            WHERE session_token_hash = :tokenHash AND expires_at > :now
            """;
        List<ReviewSessionRecord> rows = jdbc.query(
            sql,
            new MapSqlParameterSource()
                .addValue("tokenHash", sessionTokenHash)
                .addValue("now", Timestamp.from(now)),
            (rs, rowNum) -> new ReviewSessionRecord(
                rs.getString("session_token_hash"),
                rs.getString("account_source"),
                rs.getString("account_ref"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getTimestamp("expires_at").toInstant()
            )
        );
        return rows.stream().findFirst();
    }

    @Override
    public void deleteSession(String sessionTokenHash) {
        jdbc.update(
            "DELETE FROM visualization_bim_lw_public_review_sessions WHERE session_token_hash = :tokenHash",
            new MapSqlParameterSource("tokenHash", sessionTokenHash)
        );
    }

    @Override
    public void deleteExpiredSessions(Instant now) {
        jdbc.update(
            "DELETE FROM visualization_bim_lw_public_review_sessions WHERE expires_at <= :now",
            new MapSqlParameterSource("now", Timestamp.from(now))
        );
    }

    @Override
    public List<ViewpointRecord> listViewpoints(
        long shareId,
        String bindingDigest,
        boolean includeDeleted,
        int offset,
        int limit
    ) {
        String sql = includeDeleted
            ? """
              SELECT id, share_id, project_id, binding_digest, kind, name, version,
                     created_by_username, created_by_display_name, updated_by_username,
                     binding_json, payload_json, idempotency_key, created_at, updated_at, deleted_at
              FROM visualization_bim_lw_public_review_viewpoints
              WHERE share_id = :shareId AND binding_digest = :bindingDigest
              ORDER BY created_at DESC, id DESC
              LIMIT :limit OFFSET :offset
              """
            : """
              SELECT id, share_id, project_id, binding_digest, kind, name, version,
                     created_by_username, created_by_display_name, updated_by_username,
                     binding_json, payload_json, idempotency_key, created_at, updated_at, deleted_at
              FROM visualization_bim_lw_public_review_viewpoints
              WHERE share_id = :shareId AND binding_digest = :bindingDigest AND deleted_at IS NULL
              ORDER BY created_at DESC, id DESC
              LIMIT :limit OFFSET :offset
              """;
        return jdbc.query(
            sql,
            new MapSqlParameterSource()
                .addValue("shareId", shareId)
                .addValue("bindingDigest", bindingDigest)
                .addValue("limit", limit)
                .addValue("offset", offset),
            JdbcPublicBimLwPreviewReviewStore::mapViewpoint
        );
    }

    @Override
    public Optional<ViewpointRecord> findViewpoint(long shareId, String id) {
        String sql = """
            SELECT id, share_id, project_id, binding_digest, kind, name, version,
                   created_by_username, created_by_display_name, updated_by_username,
                   binding_json, payload_json, idempotency_key, created_at, updated_at, deleted_at
            FROM visualization_bim_lw_public_review_viewpoints
            WHERE share_id = :shareId AND id = :id
            """;
        List<ViewpointRecord> rows = jdbc.query(
            sql,
            new MapSqlParameterSource()
                .addValue("shareId", shareId)
                .addValue("id", id),
            JdbcPublicBimLwPreviewReviewStore::mapViewpoint
        );
        return rows.stream().findFirst();
    }

    @Override
    public Optional<ViewpointRecord> findViewpointByIdempotencyKey(
        long shareId,
        String createdByUsername,
        String idempotencyKey
    ) {
        String sql = """
            SELECT id, share_id, project_id, binding_digest, kind, name, version,
                   created_by_username, created_by_display_name, updated_by_username,
                   binding_json, payload_json, idempotency_key, created_at, updated_at, deleted_at
            FROM visualization_bim_lw_public_review_viewpoints
            WHERE share_id = :shareId
              AND created_by_username = :username
              AND idempotency_key = :idempotencyKey
            """;
        List<ViewpointRecord> rows = jdbc.query(
            sql,
            new MapSqlParameterSource()
                .addValue("shareId", shareId)
                .addValue("username", createdByUsername)
                .addValue("idempotencyKey", idempotencyKey),
            JdbcPublicBimLwPreviewReviewStore::mapViewpoint
        );
        return rows.stream().findFirst();
    }

    @Override
    public long countActiveViewpoints(long shareId) {
        Long count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM visualization_bim_lw_public_review_viewpoints WHERE share_id = :shareId AND deleted_at IS NULL",
            new MapSqlParameterSource("shareId", shareId),
            Long.class
        );
        return count == null ? 0L : count;
    }

    @Override
    public void insertViewpoint(ViewpointRecord record) {
        String sql = """
            INSERT INTO visualization_bim_lw_public_review_viewpoints (
                id, share_id, project_id, binding_digest, kind, name, version,
                created_by_username, created_by_display_name, updated_by_username,
                binding_json, payload_json, idempotency_key, created_at, updated_at, deleted_at
            ) VALUES (
                :id, :shareId, :projectId, :bindingDigest, :kind, :name, :version,
                :createdByUsername, :createdByDisplayName, :updatedByUsername,
                :bindingJson, :payloadJson, :idempotencyKey, :createdAt, :updatedAt, :deletedAt
            )
            """;
        jdbc.update(sql, new MapSqlParameterSource()
            .addValue("id", record.id())
            .addValue("shareId", record.shareId())
            .addValue("projectId", record.projectId())
            .addValue("bindingDigest", record.bindingDigest())
            .addValue("kind", record.kind())
            .addValue("name", record.name())
            .addValue("version", record.version())
            .addValue("createdByUsername", record.createdByUsername())
            .addValue("createdByDisplayName", record.createdByDisplayName())
            .addValue("updatedByUsername", record.updatedByUsername())
            .addValue("bindingJson", record.bindingJson())
            .addValue("payloadJson", record.payloadJson())
            .addValue("idempotencyKey", record.idempotencyKey())
            .addValue("createdAt", Timestamp.from(record.createdAt()))
            .addValue("updatedAt", Timestamp.from(record.updatedAt()))
            .addValue("deletedAt", record.deletedAt() == null ? null : Timestamp.from(record.deletedAt())));
    }

    @Override
    public boolean softDeleteViewpoint(
        long shareId,
        String id,
        long expectedVersion,
        String updatedByUsername,
        Instant now
    ) {
        String sql = """
            UPDATE visualization_bim_lw_public_review_viewpoints
            SET deleted_at = :now,
                updated_at = :now,
                updated_by_username = :updatedBy,
                version = version + 1
            WHERE share_id = :shareId
              AND id = :id
              AND version = :expectedVersion
              AND deleted_at IS NULL
            """;
        int updated = jdbc.update(sql, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("updatedBy", updatedByUsername)
            .addValue("shareId", shareId)
            .addValue("id", id)
            .addValue("expectedVersion", expectedVersion));
        return updated == 1;
    }

    private static ViewpointRecord mapViewpoint(ResultSet rs, int rowNum) throws SQLException {
        Timestamp deletedTs = rs.getTimestamp("deleted_at");
        return new ViewpointRecord(
            rs.getString("id"),
            rs.getLong("share_id"),
            rs.getLong("project_id"),
            rs.getString("binding_digest"),
            rs.getString("kind"),
            rs.getString("name"),
            rs.getLong("version"),
            rs.getString("created_by_username"),
            rs.getString("created_by_display_name"),
            rs.getString("updated_by_username"),
            rs.getString("binding_json"),
            rs.getString("payload_json"),
            rs.getString("idempotency_key"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant(),
            deletedTs == null ? null : deletedTs.toInstant()
        );
    }
}
