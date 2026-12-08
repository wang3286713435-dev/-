package com.zhuoyu.delivery.core.notification.application;

import com.zhuoyu.delivery.core.notification.dto.NotificationDtos.NotificationItemResponse;
import com.zhuoyu.delivery.core.notification.dto.NotificationDtos.NotificationListResponse;
import com.zhuoyu.delivery.core.notification.dto.NotificationDtos.NotificationUnreadCountResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationApplicationService {

    private static final RowMapper<NotificationItemResponse> NOTIFICATION_ROW_MAPPER =
        NotificationApplicationService::mapNotification;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public NotificationApplicationService(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public NotificationListResponse listMyNotifications(Long userId, boolean unreadOnly, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        String unreadClause = unreadOnly ? "AND read_at IS NULL" : "";
        String sql = """
            SELECT id, notification_code, notification_type, severity, title, message,
                   source_module, action_label, action_url, active, read_at, resolved_at,
                   created_at, updated_at
            FROM core_notifications
            WHERE recipient_user_id = :userId
              AND deleted = 0
              AND active = 1
              AND notification_type <> 'COLLAB_FILE_UPLOAD_AVAILABLE'
              %s
            ORDER BY CASE severity
                WHEN 'CRITICAL' THEN 0
                WHEN 'WARNING' THEN 1
                ELSE 2
              END,
              read_at IS NOT NULL,
              created_at DESC
            LIMIT :limit
            """.formatted(unreadClause);
        List<NotificationItemResponse> items = jdbcTemplate.query(
            sql,
            new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("limit", safeLimit),
            NOTIFICATION_ROW_MAPPER
        );
        return new NotificationListResponse(items, unreadCount(userId).unreadCount());
    }

    public NotificationUnreadCountResponse unreadCount(Long userId) {
        Long count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM core_notifications
            WHERE recipient_user_id = :userId
              AND deleted = 0
              AND active = 1
              AND notification_type <> 'COLLAB_FILE_UPLOAD_AVAILABLE'
              AND read_at IS NULL
            """, new MapSqlParameterSource("userId", userId), Long.class);
        return new NotificationUnreadCountResponse(count == null ? 0L : count);
    }

    @Transactional
    public void markRead(Long userId, Long notificationId) {
        int updated = jdbcTemplate.update("""
            UPDATE core_notifications
            SET read_at = COALESCE(read_at, CURRENT_TIMESTAMP),
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id
              AND recipient_user_id = :userId
              AND deleted = 0
              AND notification_type <> 'COLLAB_FILE_UPLOAD_AVAILABLE'
            """, new MapSqlParameterSource()
            .addValue("id", notificationId)
            .addValue("userId", userId));
        if (updated == 0) {
            throw new BusinessException("CORE_NOTIFICATION_NOT_FOUND", "通知不存在或无权访问", HttpStatus.NOT_FOUND);
        }
    }

    @Transactional
    public void markAllRead(Long userId) {
        jdbcTemplate.update("""
            UPDATE core_notifications
            SET read_at = COALESCE(read_at, CURRENT_TIMESTAMP),
                updated_at = CURRENT_TIMESTAMP
            WHERE recipient_user_id = :userId
              AND deleted = 0
              AND active = 1
              AND notification_type <> 'COLLAB_FILE_UPLOAD_AVAILABLE'
              AND read_at IS NULL
            """, new MapSqlParameterSource("userId", userId));
    }

    @Transactional
    public void notifySuperAdmins(
        String codePrefix,
        String type,
        String severity,
        String title,
        String message,
        String sourceModule,
        String sourceRefType,
        String sourceRefId,
        String actionLabel,
        String actionUrl
    ) {
        List<Long> adminIds = jdbcTemplate.query("""
            SELECT DISTINCT employee.id
            FROM core_users employee
            JOIN core_user_system_roles assignment
              ON assignment.user_id = employee.id
             AND assignment.deleted = 0
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.code = 'SUPER_ADMIN'
             AND role.deleted = 0
            WHERE employee.deleted = 0
              AND employee.status = 'ACTIVE'
            ORDER BY employee.id
            """, new MapSqlParameterSource(), (rs, rowNum) -> rs.getLong("id"));
        for (Long adminId : adminIds) {
            upsertSystemNotification(
                adminId,
                codePrefix + ":USER:" + adminId,
                type,
                severity,
                title,
                message,
                sourceModule,
                sourceRefType,
                sourceRefId,
                actionLabel,
                actionUrl,
                Map.of()
            );
        }
    }

    @Transactional
    public void resolveSuperAdminNotifications(String codePrefix) {
        jdbcTemplate.update("""
            UPDATE core_notifications
            SET active = 0,
                resolved_at = COALESCE(resolved_at, CURRENT_TIMESTAMP),
                updated_at = CURRENT_TIMESTAMP
            WHERE notification_code LIKE :codePattern
              AND deleted = 0
              AND active = 1
            """, new MapSqlParameterSource("codePattern", codePrefix + ":%"));
    }

    @Transactional
    public int notifyProjectRoleUsers(
        Long projectId,
        Set<String> roleCodes,
        String codePrefix,
        String type,
        String severity,
        String title,
        String message,
        String sourceModule,
        String sourceRefType,
        String sourceRefId,
        String actionLabel,
        String actionUrl
    ) {
        if (projectId == null || roleCodes == null || roleCodes.isEmpty()) {
            return 0;
        }
        List<Long> userIds = jdbcTemplate.query("""
            SELECT DISTINCT u.id
            FROM core_user_project_roles upr
            JOIN core_roles r ON r.id = upr.role_id
                AND r.deleted = 0
            JOIN core_users u ON u.id = upr.user_id
                AND u.deleted = 0
                AND u.status = 'ACTIVE'
            WHERE upr.project_id = :projectId
              AND upr.deleted = 0
              AND r.code IN (:roleCodes)
            ORDER BY u.id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleCodes", roleCodes), (rs, rowNum) -> rs.getLong("id"));
        int count = 0;
        for (Long userId : userIds) {
            upsertSystemNotification(
                userId,
                codePrefix + ":USER:" + userId,
                type,
                severity,
                title,
                message,
                sourceModule,
                sourceRefType,
                sourceRefId,
                actionLabel,
                actionUrl,
                Map.of()
            );
            count++;
        }
        return count;
    }

    @Transactional
    public void resolveNotificationsByCodePrefix(String codePrefix) {
        jdbcTemplate.update("""
            UPDATE core_notifications
            SET active = 0,
                resolved_at = COALESCE(resolved_at, CURRENT_TIMESTAMP),
                updated_at = CURRENT_TIMESTAMP
            WHERE notification_code LIKE :codePattern
              AND deleted = 0
              AND active = 1
            """, new MapSqlParameterSource("codePattern", codePrefix + ":%"));
    }

    @Transactional
    public void resolveNotificationsExceptPrefixes(String rootPrefix, Collection<String> activePrefixes) {
        if (rootPrefix == null || rootPrefix.isBlank()) {
            return;
        }
        if (activePrefixes == null || activePrefixes.isEmpty()) {
            resolveNotificationsByCodePrefix(rootPrefix);
            return;
        }
        jdbcTemplate.update("""
            UPDATE core_notifications
            SET active = 0,
                resolved_at = COALESCE(resolved_at, CURRENT_TIMESTAMP),
                updated_at = CURRENT_TIMESTAMP
            WHERE notification_code LIKE :rootPattern
              AND deleted = 0
              AND active = 1
              AND NOT (
                """ + activePrefixPredicate(activePrefixes.size()) + """
              )
            """, exceptionResolveParams(rootPrefix, activePrefixes));
    }

    @Transactional
    public void upsertSystemNotification(
        Long recipientUserId,
        String notificationCode,
        String type,
        String severity,
        String title,
        String message,
        String sourceModule,
        String sourceRefType,
        String sourceRefId,
        String actionLabel,
        String actionUrl,
        Map<String, Object> metadata
    ) {
        String normalizedSeverity = normalizeSeverity(severity);
        jdbcTemplate.update("""
            INSERT INTO core_notifications (
                notification_code, recipient_user_id, notification_type, severity, title, message,
                source_module, source_ref_type, source_ref_id, action_label, action_url,
                active, metadata_json, deleted, created_at, updated_at
            ) VALUES (
                :notificationCode, :recipientUserId, :type, :severity, :title, :message,
                :sourceModule, :sourceRefType, :sourceRefId, :actionLabel, :actionUrl,
                1, :metadataJson, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
            )
            ON DUPLICATE KEY UPDATE
                recipient_user_id = VALUES(recipient_user_id),
                notification_type = VALUES(notification_type),
                severity = VALUES(severity),
                title = VALUES(title),
                message = VALUES(message),
                source_module = VALUES(source_module),
                source_ref_type = VALUES(source_ref_type),
                source_ref_id = VALUES(source_ref_id),
                action_label = VALUES(action_label),
                action_url = VALUES(action_url),
                active = 1,
                resolved_at = NULL,
                metadata_json = VALUES(metadata_json),
                deleted = 0,
                updated_at = CURRENT_TIMESTAMP
            """, notificationParams(
            recipientUserId,
            notificationCode,
            type,
            normalizedSeverity,
            title,
            message,
            sourceModule,
            sourceRefType,
            sourceRefId,
            actionLabel,
            actionUrl,
            metadata
        ));
    }

    private MapSqlParameterSource notificationParams(
        Long recipientUserId,
        String notificationCode,
        String type,
        String severity,
        String title,
        String message,
        String sourceModule,
        String sourceRefType,
        String sourceRefId,
        String actionLabel,
        String actionUrl,
        Map<String, Object> metadata
    ) {
        return new MapSqlParameterSource()
            .addValue("recipientUserId", recipientUserId)
            .addValue("notificationCode", notificationCode)
            .addValue("type", type)
            .addValue("severity", severity)
            .addValue("title", trimToLimit(title, 160))
            .addValue("message", trimToLimit(message, 1000))
            .addValue("sourceModule", blankToDefault(sourceModule, "SYSTEM"))
            .addValue("sourceRefType", blankToNull(sourceRefType))
            .addValue("sourceRefId", blankToNull(sourceRefId))
            .addValue("actionLabel", blankToNull(actionLabel))
            .addValue("actionUrl", blankToNull(actionUrl))
            .addValue("metadataJson", metadata == null || metadata.isEmpty() ? null : metadata.toString());
    }

    private static String activePrefixPredicate(int size) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                builder.append(" OR ");
            }
            builder.append("notification_code LIKE :activePattern").append(i);
        }
        return builder.toString();
    }

    private static MapSqlParameterSource exceptionResolveParams(String rootPrefix, Collection<String> activePrefixes) {
        MapSqlParameterSource params = new MapSqlParameterSource("rootPattern", rootPrefix + ":%");
        int index = 0;
        for (String prefix : activePrefixes) {
            params.addValue("activePattern" + index, prefix + ":%");
            index++;
        }
        return params;
    }

    private static NotificationItemResponse mapNotification(ResultSet rs, int rowNum) throws SQLException {
        Instant readAt = toInstant(rs.getTimestamp("read_at"));
        return new NotificationItemResponse(
            rs.getLong("id"),
            rs.getString("notification_code"),
            rs.getString("notification_type"),
            rs.getString("severity"),
            rs.getString("title"),
            rs.getString("message"),
            rs.getString("source_module"),
            rs.getString("action_label"),
            rs.getString("action_url"),
            rs.getBoolean("active"),
            readAt != null,
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at")),
            readAt,
            toInstant(rs.getTimestamp("resolved_at"))
        );
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String normalizeSeverity(String severity) {
        if (severity == null || severity.isBlank()) {
            return "INFO";
        }
        String normalized = severity.trim().toUpperCase();
        return switch (normalized) {
            case "CRITICAL", "WARNING", "INFO" -> normalized;
            default -> "INFO";
        };
    }

    private static String trimToLimit(String value, int limit) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.length() <= limit) {
            return normalized;
        }
        return normalized.substring(0, limit);
    }

    private static String blankToDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
