package com.zhuoyu.delivery.mobile.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcMobileSessionStore implements MobileSessionStore {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcMobileSessionStore(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UserSessionAccount> lockUserForSession(Long userId) {
        return jdbcTemplate.query("""
            SELECT status, account_type, auth_version
            FROM core_users
            WHERE id = :userId
              AND deleted = 0
            FOR UPDATE
            """, new MapSqlParameterSource("userId", userId),
            (resultSet, rowNumber) -> new UserSessionAccount(
                resultSet.getString("status"),
                resultSet.getString("account_type"),
                resultSet.getLong("auth_version")
            )).stream().findFirst();
    }

    @Override
    public Optional<RefreshBinding> findRefreshBinding(String refreshTokenHash) {
        return jdbcTemplate.queryForList("""
            SELECT user_id
            FROM mobile_device_sessions
            WHERE refresh_token_hash = :refreshTokenHash
            """, new MapSqlParameterSource("refreshTokenHash", refreshTokenHash), Long.class)
            .stream()
            .findFirst()
            .map(RefreshBinding::new);
    }

    @Override
    public void upsert(IssueSessionCommand command) {
        MapSqlParameterSource parameters = issueParameters(command);
        int updated = jdbcTemplate.update("""
            UPDATE mobile_device_sessions
            SET device_name = :deviceName,
                user_auth_version = :userAuthVersion,
                platform = :platform,
                system_info = :systemInfo,
                access_token_hash = :accessTokenHash,
                refresh_token_hash = :refreshTokenHash,
                access_expires_at = :accessExpiresAt,
                refresh_expires_at = :refreshExpiresAt,
                current_project_id = :currentProjectId,
                status = 'ACTIVE',
                rotation_counter = rotation_counter + 1,
                last_seen_at = :now,
                revoked_at = NULL,
                updated_at = :now
            WHERE user_id = :userId AND device_id = :deviceId
            """, parameters);
        if (updated == 1) {
            return;
        }
        try {
            jdbcTemplate.update("""
                INSERT INTO mobile_device_sessions (
                    user_id, user_auth_version, device_id, device_name, platform, system_info,
                    access_token_hash, refresh_token_hash,
                    access_expires_at, refresh_expires_at, current_project_id,
                    status, rotation_counter, last_seen_at
                ) VALUES (
                    :userId, :userAuthVersion, :deviceId, :deviceName, :platform, :systemInfo,
                    :accessTokenHash, :refreshTokenHash,
                    :accessExpiresAt, :refreshExpiresAt, :currentProjectId,
                    'ACTIVE', 0, :now
                )
                """, parameters);
        } catch (DuplicateKeyException exception) {
            int racedUpdate = jdbcTemplate.update("""
                UPDATE mobile_device_sessions
                SET device_name = :deviceName,
                    user_auth_version = :userAuthVersion,
                    platform = :platform,
                    system_info = :systemInfo,
                    access_token_hash = :accessTokenHash,
                    refresh_token_hash = :refreshTokenHash,
                    access_expires_at = :accessExpiresAt,
                    refresh_expires_at = :refreshExpiresAt,
                    current_project_id = :currentProjectId,
                    status = 'ACTIVE',
                    rotation_counter = rotation_counter + 1,
                    last_seen_at = :now,
                    revoked_at = NULL,
                    updated_at = :now
                WHERE user_id = :userId AND device_id = :deviceId
                """, parameters);
            if (racedUpdate != 1) {
                throw exception;
            }
        }
    }

    @Override
    public Optional<SessionRecord> findByRefreshHashForUpdate(String refreshTokenHash) {
        List<SessionRecord> rows = jdbcTemplate.query("""
            SELECT s.id, s.user_id, s.device_id, s.device_name, s.platform, s.system_info,
                   s.current_project_id, s.status, u.status AS user_status,
                   s.refresh_expires_at, s.last_seen_at,
                   s.user_auth_version AS session_user_auth_version,
                   u.auth_version AS current_user_auth_version
            FROM mobile_device_sessions s
            JOIN core_users u ON u.id = s.user_id
                AND u.deleted = 0
                AND u.account_type = 'COMPANY'
            WHERE s.refresh_token_hash = :refreshTokenHash
            FOR UPDATE
            """, new MapSqlParameterSource("refreshTokenHash", refreshTokenHash), JdbcMobileSessionStore::mapSession);
        return rows.stream().findFirst();
    }

    @Override
    public void rotate(RotateSessionCommand command) {
        int updated = jdbcTemplate.update("""
            UPDATE mobile_device_sessions
            SET access_token_hash = :accessTokenHash,
                refresh_token_hash = :refreshTokenHash,
                access_expires_at = :accessExpiresAt,
                refresh_expires_at = :refreshExpiresAt,
                rotation_counter = rotation_counter + 1,
                last_seen_at = :now,
                updated_at = :now
            WHERE id = :sessionId
              AND refresh_token_hash = :expectedRefreshTokenHash
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("sessionId", command.sessionId())
            .addValue("expectedRefreshTokenHash", command.expectedRefreshTokenHash())
            .addValue("accessTokenHash", command.accessTokenHash())
            .addValue("refreshTokenHash", command.refreshTokenHash())
            .addValue("accessExpiresAt", Timestamp.from(command.accessExpiresAt()))
            .addValue("refreshExpiresAt", Timestamp.from(command.refreshExpiresAt()))
            .addValue("now", Timestamp.from(command.now())));
        if (updated != 1) {
            throw new IllegalStateException("mobile refresh token rotation lost its row lock");
        }
    }

    @Override
    public Optional<AccessSessionRecord> findByAccessHash(String accessTokenHash, Instant now) {
        List<AccessSessionRecord> rows = jdbcTemplate.query("""
            SELECT s.id, s.user_id, u.username, s.device_id, s.current_project_id,
                   s.access_expires_at, u.status AS user_status, u.account_type,
                   s.user_auth_version AS user_auth_version
            FROM mobile_device_sessions s
            JOIN core_users u ON u.id = s.user_id AND u.deleted = 0
            WHERE s.access_token_hash = :accessTokenHash
              AND s.status = 'ACTIVE'
              AND s.access_expires_at > :now
              AND u.account_type = 'COMPANY'
            """, new MapSqlParameterSource()
            .addValue("accessTokenHash", accessTokenHash)
            .addValue("now", Timestamp.from(now)), JdbcMobileSessionStore::mapAccessSession);
        return rows.stream().findFirst();
    }

    @Override
    public boolean revokeOwnedDevice(Long userId, String deviceId, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE mobile_device_sessions
            SET status = 'REVOKED', revoked_at = :now, updated_at = :now
            WHERE user_id = :userId AND device_id = :deviceId AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("deviceId", deviceId)
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    @Override
    public List<DeviceSessionRecord> listActiveByUser(Long userId) {
        return jdbcTemplate.query("""
            SELECT id, device_id, device_name, platform, system_info, created_at, last_seen_at
            FROM mobile_device_sessions
            WHERE user_id = :userId AND status = 'ACTIVE'
            ORDER BY last_seen_at DESC, id DESC
            """, new MapSqlParameterSource("userId", userId), (rs, rowNum) -> new DeviceSessionRecord(
                rs.getLong("id"),
                rs.getString("device_id"),
                rs.getString("device_name"),
                rs.getString("platform"),
                rs.getString("system_info"),
                rs.getTimestamp("created_at").toInstant(),
                nullableInstant(rs.getTimestamp("last_seen_at"))
            ));
    }

    @Override
    public boolean updateCurrentProject(Long sessionId, Long userId, Long projectId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE mobile_device_sessions
            SET current_project_id = :projectId, last_seen_at = :now, updated_at = :now
            WHERE id = :sessionId AND user_id = :userId AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("userId", userId)
            .addValue("projectId", projectId)
            .addValue("now", Timestamp.from(now))) == 1;
    }

    private MapSqlParameterSource issueParameters(IssueSessionCommand command) {
        return new MapSqlParameterSource()
            .addValue("userId", command.userId())
            .addValue("userAuthVersion", command.userAuthVersion())
            .addValue("deviceId", command.deviceId())
            .addValue("deviceName", command.deviceName())
            .addValue("platform", command.platform())
            .addValue("systemInfo", command.systemInfo())
            .addValue("accessTokenHash", command.accessTokenHash())
            .addValue("refreshTokenHash", command.refreshTokenHash())
            .addValue("accessExpiresAt", Timestamp.from(command.accessExpiresAt()))
            .addValue("refreshExpiresAt", Timestamp.from(command.refreshExpiresAt()))
            .addValue("currentProjectId", command.currentProjectId())
            .addValue("now", Timestamp.from(command.now()));
    }

    private static SessionRecord mapSession(ResultSet resultSet, int rowNum) throws SQLException {
        return new SessionRecord(
            resultSet.getLong("id"),
            resultSet.getLong("user_id"),
            resultSet.getString("device_id"),
            resultSet.getString("device_name"),
            resultSet.getString("platform"),
            resultSet.getString("system_info"),
            nullableLong(resultSet, "current_project_id"),
            resultSet.getString("status"),
            resultSet.getString("user_status"),
            resultSet.getTimestamp("refresh_expires_at").toInstant(),
            nullableInstant(resultSet.getTimestamp("last_seen_at")),
            resultSet.getLong("session_user_auth_version"),
            resultSet.getLong("current_user_auth_version")
        );
    }

    private static AccessSessionRecord mapAccessSession(ResultSet resultSet, int rowNum) throws SQLException {
        return new AccessSessionRecord(
            resultSet.getLong("id"),
            resultSet.getLong("user_id"),
            resultSet.getString("username"),
            resultSet.getString("device_id"),
            nullableLong(resultSet, "current_project_id"),
            resultSet.getTimestamp("access_expires_at").toInstant(),
            resultSet.getString("user_status"),
            resultSet.getString("account_type"),
            resultSet.getLong("user_auth_version")
        );
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        return resultSet.getObject(column) == null ? null : resultSet.getLong(column);
    }

    private static Instant nullableInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
