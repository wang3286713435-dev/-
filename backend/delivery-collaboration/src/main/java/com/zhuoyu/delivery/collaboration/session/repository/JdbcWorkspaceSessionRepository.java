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
                token_hash, user_id, project_id, member_id,
                member_auth_version, status, expires_at
            ) VALUES (
                :tokenHash, :userId, :projectId, :memberId,
                :memberAuthVersion, 'ACTIVE', :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("tokenHash", session.tokenDigest().value())
            .addValue("userId", session.userId())
            .addValue("projectId", session.projectId())
            .addValue("memberId", session.memberId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("expiresAt", Timestamp.from(session.expiresAt())), keyHolder, new String[] {"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "workspace session id").longValue();
    }

    public Optional<WorkspaceSession> findActive(TokenDigest tokenDigest, Instant now) {
        List<WorkspaceSession> rows = jdbcTemplate.query("""
            SELECT id, user_id, project_id, member_id, member_auth_version, expires_at
            FROM collab_workspace_sessions
            WHERE token_hash = :tokenHash
              AND status = 'ACTIVE'
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("tokenHash", tokenDigest.value())
            .addValue("now", Timestamp.from(now)), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public Optional<WorkspaceSession> findActiveById(Long sessionId, Instant now) {
        List<WorkspaceSession> rows = jdbcTemplate.query("""
            SELECT id, user_id, project_id, member_id, member_auth_version, expires_at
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

    private static WorkspaceSession map(ResultSet resultSet, int rowNum) throws SQLException {
        return new WorkspaceSession(
            resultSet.getLong("id"),
            resultSet.getLong("user_id"),
            resultSet.getLong("project_id"),
            resultSet.getLong("member_id"),
            resultSet.getLong("member_auth_version"),
            resultSet.getTimestamp("expires_at").toInstant()
        );
    }
}
