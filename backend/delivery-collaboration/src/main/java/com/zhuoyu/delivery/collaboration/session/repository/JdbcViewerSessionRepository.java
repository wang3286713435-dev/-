package com.zhuoyu.delivery.collaboration.session.repository;

import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.ViewerSession;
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
public class JdbcViewerSessionRepository {

    private static final RowMapper<ViewerSession> ROW_MAPPER = JdbcViewerSessionRepository::map;
    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcViewerSessionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long insert(ViewerSession.New session) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO collab_viewer_sessions (
                handle_hash, cookie_hash, workspace_session_id, user_id,
                project_id, member_id, member_auth_version, job_id,
                revision_id, revision_checksum, lightweight_name, status, expires_at
            ) VALUES (
                :handleHash, :cookieHash, :workspaceSessionId, :userId,
                :projectId, :memberId, :memberAuthVersion, :jobId,
                :revisionId, :revisionChecksum, :lightweightName, 'ACTIVE', :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("handleHash", session.handleDigest().value())
            .addValue("cookieHash", session.cookieDigest().value())
            .addValue("workspaceSessionId", session.workspaceSessionId())
            .addValue("userId", session.userId())
            .addValue("projectId", session.projectId())
            .addValue("memberId", session.memberId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("jobId", session.jobId())
            .addValue("revisionId", session.revisionId())
            .addValue("revisionChecksum", session.revisionChecksum())
            .addValue("lightweightName", session.lightweightName())
            .addValue("expiresAt", Timestamp.from(session.expiresAt())), keyHolder, new String[] {"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "viewer session id").longValue();
    }

    public Optional<ViewerSession> findActive(TokenDigest handleDigest, Instant now) {
        List<ViewerSession> rows = jdbcTemplate.query("""
            SELECT id, workspace_session_id, user_id, project_id, member_id,
                   member_auth_version, job_id, revision_id, revision_checksum,
                   lightweight_name, cookie_hash,
                   expires_at
            FROM collab_viewer_sessions
            WHERE handle_hash = :handleHash
              AND status = 'ACTIVE'
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("handleHash", handleDigest.value())
            .addValue("now", Timestamp.from(now)), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public int revokeActiveForMember(Long projectId, Long memberId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE collab_viewer_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE project_id = :projectId
              AND member_id = :memberId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("now", Timestamp.from(now)));
    }

    private static ViewerSession map(ResultSet resultSet, int rowNum) throws SQLException {
        return new ViewerSession(
            resultSet.getLong("id"),
            resultSet.getLong("workspace_session_id"),
            resultSet.getLong("user_id"),
            resultSet.getLong("project_id"),
            resultSet.getLong("member_id"),
            resultSet.getLong("member_auth_version"),
            resultSet.getLong("job_id"),
            resultSet.getObject("revision_id", Long.class),
            resultSet.getString("revision_checksum"),
            resultSet.getString("lightweight_name"),
            new TokenDigest(resultSet.getString("cookie_hash")),
            resultSet.getTimestamp("expires_at").toInstant()
        );
    }
}
