package com.zhuoyu.delivery.collaboration.security.csrf;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcCsrfNonceRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcCsrfNonceRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<RootWebSession> findValidRootForIssueForUpdate(
        String sessionId,
        Long userId,
        Long accountAuthVersion,
        Instant now
    ) {
        return jdbcTemplate.query("""
            SELECT session_id, user_id, account_auth_version, expires_at
            FROM core_user_web_sessions
            WHERE session_id = :sessionId
              AND user_id = :userId
              AND account_auth_version = :accountAuthVersion
              AND status = 'ACTIVE'
              AND expires_at > :now
            FOR UPDATE
            """, bindingParameters(sessionId, accountAuthVersion, now)
            .addValue("userId", userId),
            (resultSet, rowNumber) -> new RootWebSession(
                resultSet.getString("session_id"),
                resultSet.getLong("user_id"),
                resultSet.getLong("account_auth_version"),
                resultSet.getTimestamp("expires_at").toInstant()
            )).stream().findFirst();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<RootWebSession> findValidRootForValidationForUpdate(
        String sessionId,
        Long userId,
        Long accountAuthVersion,
        Instant now
    ) {
        return jdbcTemplate.query("""
            SELECT session_id, user_id, account_auth_version, expires_at
            FROM core_user_web_sessions
            WHERE session_id = :sessionId
              AND user_id = :userId
              AND account_auth_version = :accountAuthVersion
              AND status = 'ACTIVE'
              AND expires_at > :now
            FOR UPDATE
            """, bindingParameters(sessionId, accountAuthVersion, now)
            .addValue("userId", userId),
            (resultSet, rowNumber) -> new RootWebSession(
                resultSet.getString("session_id"),
                resultSet.getLong("user_id"),
                resultSet.getLong("account_auth_version"),
                resultSet.getTimestamp("expires_at").toInstant()
            )).stream().findFirst();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockRootForUpdate(String sessionId) {
        return !jdbcTemplate.queryForList("""
            SELECT session_id
            FROM core_user_web_sessions
            WHERE session_id = :sessionId
            FOR UPDATE
            """, new MapSqlParameterSource("sessionId", sessionId), String.class).isEmpty();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int revokeExpired(String sessionId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE core_user_web_session_csrf_nonces
            SET status = 'REVOKED',
                revoked_at = COALESCE(revoked_at, :now)
            WHERE session_id = :sessionId
              AND status = 'ACTIVE'
              AND expires_at <= :now
            """, sessionAndNow(sessionId, now));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int countActive(String sessionId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_web_session_csrf_nonces
            WHERE session_id = :sessionId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource("sessionId", sessionId), Integer.class);
        return count == null ? 0 : count;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> findEvictionCandidateForUpdate(String sessionId) {
        return jdbcTemplate.queryForList("""
            SELECT id
            FROM core_user_web_session_csrf_nonces
            WHERE session_id = :sessionId
              AND status = 'ACTIVE'
            ORDER BY CASE WHEN last_used_at IS NULL THEN 0 ELSE 1 END,
                     COALESCE(last_used_at, created_at),
                     created_at,
                     id
            LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource("sessionId", sessionId), Long.class).stream().findFirst();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean revokeById(Long id, Instant now) {
        return jdbcTemplate.update("""
            UPDATE core_user_web_session_csrf_nonces
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE id = :id
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("now", Timestamp.from(now))) == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(String sessionId, String nonceHash, Instant expiresAt, Instant createdAt) {
        jdbcTemplate.update("""
            INSERT INTO core_user_web_session_csrf_nonces (
                session_id, nonce_hash, status, expires_at, created_at
            ) VALUES (
                :sessionId, :nonceHash, 'ACTIVE', :expiresAt, :createdAt
            )
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("nonceHash", nonceHash)
            .addValue("expiresAt", Timestamp.from(expiresAt))
            .addValue("createdAt", Timestamp.from(createdAt)));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<CsrfNonceRecord> findActiveForUpdate(
        String sessionId,
        String nonceHash,
        Instant now
    ) {
        List<CsrfNonceRecord> rows = jdbcTemplate.query("""
            SELECT id, session_id, nonce_hash, expires_at, last_used_at, created_at
            FROM core_user_web_session_csrf_nonces
            WHERE session_id = :sessionId
              AND nonce_hash = :nonceHash
              AND status = 'ACTIVE'
              AND expires_at > :now
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("nonceHash", nonceHash)
            .addValue("now", Timestamp.from(now)),
            (resultSet, rowNumber) -> new CsrfNonceRecord(
                resultSet.getLong("id"),
                resultSet.getString("session_id"),
                resultSet.getString("nonce_hash"),
                resultSet.getTimestamp("expires_at").toInstant(),
                nullableInstant(resultSet.getTimestamp("last_used_at")),
                resultSet.getTimestamp("created_at").toInstant()
            ));
        return rows.stream().findFirst();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean touch(Long id, String sessionId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE core_user_web_session_csrf_nonces
            SET last_used_at = :now
            WHERE id = :id
              AND session_id = :sessionId
              AND status = 'ACTIVE'
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("sessionId", sessionId)
            .addValue("now", Timestamp.from(now))) == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int revokeActiveBySessionId(String sessionId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE core_user_web_session_csrf_nonces
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE session_id = :sessionId
              AND status = 'ACTIVE'
            """, sessionAndNow(sessionId, now));
    }

    private MapSqlParameterSource bindingParameters(
        String sessionId,
        Long accountAuthVersion,
        Instant now
    ) {
        return new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("accountAuthVersion", accountAuthVersion)
            .addValue("now", Timestamp.from(now));
    }

    private MapSqlParameterSource sessionAndNow(String sessionId, Instant now) {
        return new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("now", Timestamp.from(now));
    }

    private static Instant nullableInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record RootWebSession(
        String sessionId,
        Long userId,
        Long accountAuthVersion,
        Instant expiresAt
    ) {
    }

    public record CsrfNonceRecord(
        Long id,
        String sessionId,
        String nonceHash,
        Instant expiresAt,
        Instant lastUsedAt,
        Instant createdAt
    ) {
    }
}
