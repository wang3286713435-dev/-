package com.zhuoyu.delivery.collaboration.session.repository;

import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.WorkspaceSession;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcWorkspaceSessionRepository {

    private static final RowMapper<WorkspaceSession> ROW_MAPPER = JdbcWorkspaceSessionRepository::map;
    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcWorkspaceSessionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long insert(WorkspaceSession.New session) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO collab_workspace_sessions (
                token_hash, web_session_id, user_id, account_auth_version, audience,
                project_id, member_id, member_auth_version, status, expires_at
            ) VALUES (
                :tokenHash, :webSessionId, :userId, :accountAuthVersion, :audience,
                :projectId, :memberId, :memberAuthVersion, 'ACTIVE', :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("tokenHash", session.tokenDigest().value())
            .addValue("webSessionId", session.webSessionId())
            .addValue("userId", session.userId())
            .addValue("accountAuthVersion", session.accountAuthVersion())
            .addValue("audience", session.audience())
            .addValue("projectId", session.projectId())
            .addValue("memberId", session.memberId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("expiresAt", Timestamp.from(session.expiresAt())), keyHolder, new String[] {"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "workspace session id").longValue();
    }

    @Transactional
    public void upsertBound(WorkspaceSession.New session) {
        requireCollaborationBinding(session);
        // Historical asset/upload sessions retain their immutable principal foreign key.
        jdbcTemplate.update("""
            UPDATE collab_workspace_sessions
            SET web_session_id = NULL,
                status = 'REVOKED',
                revoked_at = COALESCE(revoked_at, CURRENT_TIMESTAMP)
            WHERE web_session_id = :webSessionId
              AND project_id = :projectId
              AND (
                  user_id <> :userId
                  OR account_auth_version IS NULL
                  OR account_auth_version <> :accountAuthVersion
                  OR audience IS NULL OR audience <> 'COLLAB'
                  OR member_id <> :memberId
                  OR member_auth_version <> :memberAuthVersion
                  OR status <> 'ACTIVE'
                  OR expires_at <= CURRENT_TIMESTAMP
              )
            """, parameters(session));
        jdbcTemplate.update("""
            INSERT INTO collab_workspace_sessions (
                token_hash, web_session_id, user_id, account_auth_version, audience,
                project_id, member_id, member_auth_version, status, expires_at
            ) VALUES (
                :tokenHash, :webSessionId, :userId, :accountAuthVersion, 'COLLAB',
                :projectId, :memberId, :memberAuthVersion, 'ACTIVE', :expiresAt
            )
            ON DUPLICATE KEY UPDATE
                token_hash = VALUES(token_hash),
                expires_at = VALUES(expires_at)
            """, parameters(session));
    }

    public Optional<WorkspaceSession> findActive(TokenDigest tokenDigest, Instant now) {
        List<WorkspaceSession> rows = jdbcTemplate.query("""
            SELECT id, web_session_id, user_id, account_auth_version, audience,
                   project_id, member_id, member_auth_version, expires_at
            FROM collab_workspace_sessions
            WHERE token_hash = :tokenHash
              AND status = 'ACTIVE'
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("tokenHash", tokenDigest.value())
            .addValue("now", Timestamp.from(now)), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public Optional<WorkspaceSession> findActiveBound(
        String webSessionId,
        Long userId,
        Long accountAuthVersion,
        Long projectId,
        Instant now
    ) {
        List<WorkspaceSession> rows = jdbcTemplate.query("""
            SELECT id, web_session_id, user_id, account_auth_version, audience,
                   project_id, member_id, member_auth_version, expires_at
            FROM collab_workspace_sessions
            WHERE web_session_id = :webSessionId
              AND user_id = :userId
              AND account_auth_version = :accountAuthVersion
              AND project_id = :projectId
              AND audience = 'COLLAB'
              AND status = 'ACTIVE'
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("webSessionId", webSessionId)
            .addValue("userId", userId)
            .addValue("accountAuthVersion", accountAuthVersion)
            .addValue("projectId", projectId)
            .addValue("now", Timestamp.from(now)), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public Optional<WorkspaceSession> findActiveById(Long sessionId, Instant now) {
        List<WorkspaceSession> rows = jdbcTemplate.query("""
            SELECT id, web_session_id, user_id, account_auth_version, audience,
                   project_id, member_id, member_auth_version, expires_at
            FROM collab_workspace_sessions
            WHERE id = :sessionId
              AND status = 'ACTIVE'
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("now", Timestamp.from(now)), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public boolean revoke(TokenDigest tokenDigest, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_workspace_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE token_hash = :tokenHash
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("tokenHash", tokenDigest.value())
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    public boolean revokeById(Long sessionId, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_workspace_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE id = :sessionId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    public int revokeActiveForMember(Long projectId, Long memberId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE collab_workspace_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE project_id = :projectId
              AND member_id = :memberId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("now", Timestamp.from(now)));
    }

    public int revokeActiveForUser(Long userId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE collab_workspace_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("now", Timestamp.from(now)));
    }

    public int revokeActiveForWebSession(String webSessionId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE collab_workspace_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE web_session_id = :webSessionId
              AND audience = 'COLLAB'
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("webSessionId", webSessionId)
            .addValue("now", Timestamp.from(now)));
    }

    public boolean extendIfActive(Long sessionId, Instant newExpiresAt, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_workspace_sessions
            SET expires_at = CASE WHEN expires_at < :newExpiresAt THEN :newExpiresAt ELSE expires_at END
            WHERE id = :sessionId
              AND status = 'ACTIVE'
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("newExpiresAt", Timestamp.from(newExpiresAt))
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    private static WorkspaceSession map(ResultSet resultSet, int rowNum) throws SQLException {
        return new WorkspaceSession(
            resultSet.getLong("id"),
            resultSet.getString("web_session_id"),
            resultSet.getLong("user_id"),
            nullableLong(resultSet, "account_auth_version"),
            resultSet.getString("audience"),
            resultSet.getLong("project_id"),
            resultSet.getLong("member_id"),
            resultSet.getLong("member_auth_version"),
            resultSet.getTimestamp("expires_at").toInstant()
        );
    }

    private static MapSqlParameterSource parameters(WorkspaceSession.New session) {
        return new MapSqlParameterSource()
            .addValue("tokenHash", session.tokenDigest().value())
            .addValue("webSessionId", session.webSessionId())
            .addValue("userId", session.userId())
            .addValue("accountAuthVersion", session.accountAuthVersion())
            .addValue("projectId", session.projectId())
            .addValue("memberId", session.memberId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("expiresAt", Timestamp.from(session.expiresAt()));
    }

    private static void requireCollaborationBinding(WorkspaceSession.New session) {
        Objects.requireNonNull(session.webSessionId(), "web session id");
        Objects.requireNonNull(session.accountAuthVersion(), "account auth version");
        if (!"COLLAB".equals(session.audience())) {
            throw new IllegalArgumentException("workspace audience must be COLLAB");
        }
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }
}
