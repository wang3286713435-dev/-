package com.zhuoyu.delivery.collaboration.session.repository;

import com.zhuoyu.delivery.collaboration.session.domain.LobbySession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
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
public class JdbcLobbySessionRepository {

    private static final RowMapper<LobbySession> ROW_MAPPER = JdbcLobbySessionRepository::map;
    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcLobbySessionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long insert(LobbySession.New session) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO collab_lobby_sessions (
                token_hash,
                user_id,
                web_session_id,
                account_auth_version,
                audience,
                status,
                expires_at
            ) VALUES (
                :tokenHash,
                :userId,
                :webSessionId,
                :accountAuthVersion,
                'COLLAB',
                'ACTIVE',
                :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("tokenHash", session.tokenDigest().value())
            .addValue("userId", session.userId())
            .addValue("webSessionId", session.webSessionId())
            .addValue("accountAuthVersion", session.accountAuthVersion())
            .addValue("expiresAt", Timestamp.from(session.expiresAt())), keyHolder, new String[] {"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "lobby session id").longValue();
    }

    public Optional<LobbySession> findActive(TokenDigest tokenDigest, Instant now) {
        List<LobbySession> rows = jdbcTemplate.query("""
            SELECT id,
                   user_id,
                   web_session_id,
                   account_auth_version,
                   audience,
                   expires_at,
                   last_seen_at
            FROM collab_lobby_sessions
            WHERE token_hash = :tokenHash
              AND status = 'ACTIVE'
              AND expires_at > :now
              AND web_session_id IS NOT NULL
              AND account_auth_version IS NOT NULL
              AND audience = 'COLLAB'
            """, new MapSqlParameterSource()
            .addValue("tokenHash", tokenDigest.value())
            .addValue("now", Timestamp.from(now)), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public boolean touch(TokenDigest tokenDigest, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_lobby_sessions
            SET last_seen_at = :now
            WHERE token_hash = :tokenHash
              AND status = 'ACTIVE'
              AND expires_at > :now
              AND web_session_id IS NOT NULL
              AND account_auth_version IS NOT NULL
              AND audience = 'COLLAB'
            """, new MapSqlParameterSource()
            .addValue("tokenHash", tokenDigest.value())
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    public boolean touchAndExtend(TokenDigest tokenDigest, Instant now, Instant newExpiresAt) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_lobby_sessions
            SET last_seen_at = :now,
                expires_at = CASE WHEN expires_at < :newExpiresAt THEN :newExpiresAt ELSE expires_at END
            WHERE token_hash = :tokenHash
              AND status = 'ACTIVE'
              AND expires_at > :now
              AND web_session_id IS NOT NULL
              AND account_auth_version IS NOT NULL
              AND audience = 'COLLAB'
            """, new MapSqlParameterSource()
            .addValue("tokenHash", tokenDigest.value())
            .addValue("now", Timestamp.from(now))
            .addValue("newExpiresAt", Timestamp.from(newExpiresAt)));
        return updated == 1;
    }

    public boolean revoke(TokenDigest tokenDigest, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_lobby_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE token_hash = :tokenHash
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("tokenHash", tokenDigest.value())
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    public int revokeActiveForWebSession(String webSessionId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE collab_lobby_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE web_session_id = :webSessionId
              AND audience = 'COLLAB'
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("webSessionId", webSessionId)
            .addValue("now", Timestamp.from(now)));
    }

    private static LobbySession map(ResultSet resultSet, int rowNum) throws SQLException {
        Timestamp lastSeenAt = resultSet.getTimestamp("last_seen_at");
        return new LobbySession(
            resultSet.getLong("id"),
            resultSet.getLong("user_id"),
            resultSet.getString("web_session_id"),
            resultSet.getObject("account_auth_version", Long.class),
            resultSet.getString("audience"),
            resultSet.getTimestamp("expires_at").toInstant(),
            lastSeenAt == null ? null : lastSeenAt.toInstant()
        );
    }
}
