package com.zhuoyu.delivery.core.auth.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcUnifiedSessionRevocationRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcUnifiedSessionRevocationRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean revokeCurrentSid(
        String sessionId,
        Long userId,
        Instant now,
        String reason
    ) {
        MapSqlParameterSource parameters = parameters(sessionId, userId, now, reason);
        if (!lockCurrentRootSession(parameters)) {
            return false;
        }
        jdbc.update(
            """
            UPDATE collab_launch_tickets
            SET status = 'REVOKED'
            WHERE web_session_id = :sessionId
              AND user_id = :userId
              AND status = 'ISSUED'
              AND EXISTS (
                  SELECT 1
                  FROM core_user_web_sessions root
                  WHERE root.session_id = :sessionId
                    AND root.user_id = :userId
                    AND root.status = 'ACTIVE'
              )
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_lobby_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE web_session_id = :sessionId
              AND user_id = :userId
              AND status = 'ACTIVE'
              AND EXISTS (
                  SELECT 1
                  FROM core_user_web_sessions root
                  WHERE root.session_id = :sessionId
                    AND root.user_id = :userId
                    AND root.status = 'ACTIVE'
              )
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_workspace_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE web_session_id = :sessionId
              AND user_id = :userId
              AND status = 'ACTIVE'
              AND EXISTS (
                  SELECT 1
                  FROM core_user_web_sessions root
                  WHERE root.session_id = :sessionId
                    AND root.user_id = :userId
                    AND root.status = 'ACTIVE'
              )
            """,
            parameters
        );
        revokeWorkspaceChildren(parameters);
        jdbc.update(
            """
            UPDATE core_user_web_session_csrf_nonces
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE session_id = :sessionId
              AND status = 'ACTIVE'
              AND EXISTS (
                  SELECT 1
                  FROM core_user_web_sessions root
                  WHERE root.session_id = :sessionId
                    AND root.user_id = :userId
                    AND root.status = 'ACTIVE'
              )
            """,
            parameters
        );
        return jdbc.update(
            """
            UPDATE core_user_web_sessions
            SET status = 'REVOKED',
                refresh_token_hash = NULL,
                revoked_at = :now,
                revoke_reason = :reason,
                updated_at = :now
            WHERE session_id = :sessionId
              AND user_id = :userId
              AND status = 'ACTIVE'
            """,
            parameters
        ) == 1;
    }

    public boolean revokeAllForUser(
        Long userId,
        Long operatorId,
        Instant now,
        String reason
    ) {
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("operatorId", operatorId)
            .addValue("now", Timestamp.from(now))
            .addValue("reason", reason);
        if (!lockUserForAuthorizationChange(userId)) {
            return false;
        }
        lockActiveRootSessionsForUser(parameters);
        jdbc.update(
            """
            UPDATE collab_launch_tickets
            SET status = 'REVOKED'
            WHERE user_id = :userId
              AND status = 'ISSUED'
            """,
            parameters
        );
        int accountUpdated = jdbc.update(
            """
            UPDATE core_users
            SET auth_version = auth_version + 1,
                updated_by = :operatorId
            WHERE id = :userId
            """,
            parameters
        );
        if (accountUpdated != 1) {
            return false;
        }

        jdbc.update(
            """
            UPDATE collab_project_members
            SET messaging_episode_started_at = CASE
                    WHEN messaging_episode_auth_version <> auth_version
                    THEN CURRENT_TIMESTAMP(6)
                    ELSE messaging_episode_started_at
                END,
                messaging_episode = messaging_episode + CASE
                    WHEN messaging_episode_auth_version <> auth_version THEN 1 ELSE 0
                END,
                messaging_episode_auth_version = auth_version + 1,
                auth_version = auth_version + 1
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_lobby_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_workspace_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_viewer_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_asset_access_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_model_upload_sessions
            SET status = 'ABORTED',
                aborted_at = :now,
                upload_ticket_expires_at = :now,
                updated_at = :now
            WHERE user_id = :userId
              AND status IN ('PREPARED', 'UPLOADED')
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE core_user_web_session_csrf_nonces
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE session_id IN (
                SELECT session_id
                FROM core_user_web_sessions
                WHERE user_id = :userId
            )
              AND status = 'ACTIVE'
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE core_user_web_sessions
            SET status = 'REVOKED',
                refresh_token_hash = NULL,
                revoked_at = :now,
                revoke_reason = :reason,
                updated_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE mobile_device_sessions
            SET status = 'REVOKED',
                revoked_at = :now,
                updated_at = :now
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            """,
            parameters
        );
        return true;
    }

    public boolean lockUserForAuthorizationChange(Long userId) {
        MapSqlParameterSource parameters = new MapSqlParameterSource("userId", userId);
        List<Long> users = jdbc.query(
            """
            SELECT id
            FROM core_users
            WHERE id = :userId
            FOR UPDATE
            """,
            parameters,
            (resultSet, rowNumber) -> resultSet.getLong("id")
        );
        return users.size() == 1;
    }

    private void revokeWorkspaceChildren(MapSqlParameterSource parameters) {
        jdbc.update(
            """
            UPDATE collab_viewer_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE workspace_session_id IN (
                SELECT id
                FROM collab_workspace_sessions
                WHERE web_session_id = :sessionId
                  AND user_id = :userId
            )
              AND user_id = :userId
              AND status = 'ACTIVE'
              AND EXISTS (
                  SELECT 1
                  FROM core_user_web_sessions root
                  WHERE root.session_id = :sessionId
                    AND root.user_id = :userId
                    AND root.status = 'ACTIVE'
              )
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_asset_access_sessions
            SET status = 'REVOKED',
                revoked_at = :now
            WHERE workspace_session_id IN (
                SELECT id
                FROM collab_workspace_sessions
                WHERE web_session_id = :sessionId
                  AND user_id = :userId
            )
              AND user_id = :userId
              AND status = 'ACTIVE'
              AND EXISTS (
                  SELECT 1
                  FROM core_user_web_sessions root
                  WHERE root.session_id = :sessionId
                    AND root.user_id = :userId
                    AND root.status = 'ACTIVE'
              )
            """,
            parameters
        );
        jdbc.update(
            """
            UPDATE collab_model_upload_sessions
            SET status = 'ABORTED',
                aborted_at = :now,
                upload_ticket_expires_at = :now,
                updated_at = :now
            WHERE workspace_session_id IN (
                SELECT id
                FROM collab_workspace_sessions
                WHERE web_session_id = :sessionId
                  AND user_id = :userId
            )
              AND user_id = :userId
              AND status IN ('PREPARED', 'UPLOADED')
              AND EXISTS (
                  SELECT 1
                  FROM core_user_web_sessions root
                  WHERE root.session_id = :sessionId
                    AND root.user_id = :userId
                    AND root.status = 'ACTIVE'
              )
            """,
            parameters
        );
    }

    private boolean lockCurrentRootSession(MapSqlParameterSource parameters) {
        List<String> sessions = jdbc.query(
            """
            SELECT session_id
            FROM core_user_web_sessions
            WHERE session_id = :sessionId
              AND user_id = :userId
              AND status = 'ACTIVE'
            FOR UPDATE
            """,
            parameters,
            (resultSet, rowNumber) -> resultSet.getString("session_id")
        );
        return sessions.size() == 1;
    }

    private void lockActiveRootSessionsForUser(MapSqlParameterSource parameters) {
        jdbc.query(
            """
            SELECT session_id
            FROM core_user_web_sessions
            WHERE user_id = :userId
              AND status = 'ACTIVE'
            ORDER BY session_id
            FOR UPDATE
            """,
            parameters,
            (resultSet, rowNumber) -> resultSet.getString("session_id")
        );
    }

    private MapSqlParameterSource parameters(
        String sessionId,
        Long userId,
        Instant now,
        String reason
    ) {
        return new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("userId", userId)
            .addValue("now", Timestamp.from(now))
            .addValue("reason", reason);
    }
}
