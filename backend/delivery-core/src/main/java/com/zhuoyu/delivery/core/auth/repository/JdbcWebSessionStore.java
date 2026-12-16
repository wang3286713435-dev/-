package com.zhuoyu.delivery.core.auth.repository;

import com.zhuoyu.delivery.core.auth.domain.WebSession;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcWebSessionStore implements WebSessionStore {

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final JdbcUnifiedSessionRevocationRepository revocations;

    @Autowired
    public JdbcWebSessionStore(
        NamedParameterJdbcTemplate jdbcTemplate,
        JdbcUnifiedSessionRevocationRepository revocations
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.revocations = revocations;
    }

    public JdbcWebSessionStore(NamedParameterJdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new JdbcUnifiedSessionRevocationRepository(jdbcTemplate));
    }

    @Override
    public void create(WebSession session) {
        jdbcTemplate.update(
            """
            INSERT INTO core_user_web_sessions (
                session_id,
                user_id,
                account_auth_version,
                refresh_token_hash,
                status,
                expires_at
            ) VALUES (
                :sessionId,
                :userId,
                :accountAuthVersion,
                :refreshTokenHash,
                :status,
                :expiresAt
            )
            """,
            new MapSqlParameterSource()
                .addValue("sessionId", session.sessionId())
                .addValue("userId", session.userId())
                .addValue("accountAuthVersion", session.accountAuthVersion())
                .addValue("refreshTokenHash", session.refreshTokenHash())
                .addValue("status", session.status())
                .addValue("expiresAt", Timestamp.from(session.expiresAt()))
        );
    }

    @Override
    public Optional<WebSession> findActive(String sessionId) {
        List<WebSession> sessions = jdbcTemplate.query(
            """
            SELECT session_id,
                   user_id,
                   account_auth_version,
                   refresh_token_hash,
                   status,
                   expires_at
            FROM core_user_web_sessions
            WHERE session_id = :sessionId
              AND status = 'ACTIVE'
            """,
            Map.of("sessionId", sessionId),
            (resultSet, rowNumber) -> new WebSession(
                resultSet.getString("session_id"),
                resultSet.getLong("user_id"),
                resultSet.getLong("account_auth_version"),
                resultSet.getString("refresh_token_hash"),
                resultSet.getString("status"),
                resultSet.getTimestamp("expires_at").toInstant()
            )
        );
        return sessions.stream().findFirst();
    }

    @Override
    public boolean claimIfActive(
        String sessionId,
        Long userId,
        Long accountAuthVersion,
        Instant now
    ) {
        List<Long> accounts = jdbcTemplate.query(
            """
            SELECT id
            FROM core_users
            WHERE id = :userId
              AND auth_version = :accountAuthVersion
              AND status = 'ACTIVE'
              AND deleted = 0
            FOR SHARE
            """,
            new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("accountAuthVersion", accountAuthVersion),
            (resultSet, rowNumber) -> resultSet.getLong("id")
        );
        if (accounts.size() != 1) {
            return false;
        }
        int updated = jdbcTemplate.update(
            """
            UPDATE core_user_web_sessions
            SET last_seen_at = :now,
                updated_at = :now
            WHERE session_id = :sessionId
              AND user_id = :userId
              AND account_auth_version = :accountAuthVersion
              AND status = 'ACTIVE'
              AND expires_at > :now
            """,
            new MapSqlParameterSource()
                .addValue("sessionId", sessionId)
                .addValue("userId", userId)
                .addValue("accountAuthVersion", accountAuthVersion)
                .addValue("now", Timestamp.from(now))
        );
        return updated == 1;
    }

    @Override
    public boolean extendIfActive(
        String sessionId,
        Long userId,
        Long accountAuthVersion,
        Instant newExpiresAt,
        Instant now
    ) {
        int updated = jdbcTemplate.update(
            """
            UPDATE core_user_web_sessions
            SET expires_at = CASE WHEN expires_at < :newExpiresAt THEN :newExpiresAt ELSE expires_at END,
                last_seen_at = :now,
                updated_at = :now
            WHERE session_id = :sessionId
              AND user_id = :userId
              AND account_auth_version = :accountAuthVersion
              AND status = 'ACTIVE'
              AND expires_at > :now
            """,
            new MapSqlParameterSource()
                .addValue("sessionId", sessionId)
                .addValue("userId", userId)
                .addValue("accountAuthVersion", accountAuthVersion)
                .addValue("newExpiresAt", Timestamp.from(newExpiresAt))
                .addValue("now", Timestamp.from(now))
        );
        return updated == 1;
    }

    @Override
    public boolean rotateRefreshToken(
        String sessionId,
        String expectedRefreshTokenHash,
        String replacementRefreshTokenHash,
        Instant replacementExpiresAt,
        Instant now
    ) {
        int updated = jdbcTemplate.update(
            """
            UPDATE core_user_web_sessions
            SET refresh_token_hash = :replacementRefreshTokenHash,
                expires_at = :replacementExpiresAt,
                last_seen_at = :now,
                updated_at = :now
            WHERE session_id = :sessionId
              AND status = 'ACTIVE'
              AND refresh_token_hash = :expectedRefreshTokenHash
              AND expires_at > :now
            """,
            Map.of(
                "sessionId", sessionId,
                "expectedRefreshTokenHash", expectedRefreshTokenHash,
                "replacementRefreshTokenHash", replacementRefreshTokenHash,
                "replacementExpiresAt", Timestamp.from(replacementExpiresAt),
                "now", Timestamp.from(now)
            )
        );
        return updated == 1;
    }

    @Override
    public boolean revokeCurrent(String sessionId, Long userId, Instant now, String reason) {
        return revocations.revokeCurrentSid(sessionId, userId, now, reason);
    }
}
