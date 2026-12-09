package com.zhuoyu.delivery.integration.collaboration.uploadnotifications;

import com.zhuoyu.delivery.collaboration.file.CollaborationUploadNotificationsConfiguration;
import com.zhuoyu.delivery.collaboration.file.CollaborationUploadNotificationsGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = CollaborationUploadNotificationsConfiguration.ENABLED, havingValue = "true")
public class CollaborationUploadNotifications implements CollaborationUploadNotificationsGateway {
    private static final String SCOPE = """
        recipient_user_id = :recipient
        AND notification_type = 'COLLAB_FILE_UPLOAD_AVAILABLE'
        AND source_ref_type = 'COLLAB_PROJECT'
        AND source_ref_id = :project
        AND deleted = 0
        AND active = 1
        """;

    private final NamedParameterJdbcTemplate jdbc;

    CollaborationUploadNotifications(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordAvailable(Long recipient, Long project, String session, int ordinal) {
        // Both the notice and the file become visible only if the upload transaction commits.
        jdbc.update("""
            INSERT INTO core_notifications (
                notification_code, recipient_user_id, notification_type, severity, title, message,
                source_module, source_ref_type, source_ref_id, active, deleted
            )
            SELECT CONCAT('COLLAB_FILE_UPLOAD_AVAILABLE:', r.id, ':', s.user_id),
                   s.user_id, 'COLLAB_FILE_UPLOAD_AVAILABLE', 'INFO',
                   '文件已入库', '上传的文件已入库，可在当前项目文件列表查看。',
                   'COLLABORATION', 'COLLAB_PROJECT', CAST(s.project_id AS CHAR), 1, 0
            FROM data_file_upload_sessions s
            JOIN data_file_upload_entries e ON e.session_id = s.id
            JOIN data_file_revisions r ON r.id = e.target_revision_id
                 AND r.project_id = s.project_id AND r.file_id = e.target_file_id
                 AND r.uploaded_by = s.user_id
                 AND r.source_upload_session_id = CONCAT(s.id, ':', e.id)
            WHERE s.id = :session AND s.project_id = :project AND s.user_id = :recipient
              AND e.entry_ordinal = :ordinal AND e.state = 'AVAILABLE'
            ON DUPLICATE KEY UPDATE notification_code = core_notifications.notification_code
            """, new MapSqlParameterSource("recipient", recipient).addValue("project", project)
            .addValue("session", session).addValue("ordinal", ordinal));
    }

    @Override
    @Transactional(readOnly = true)
    public Page list(Long recipient, Long project, boolean unreadOnly, int limit) {
        var items = jdbc.query("""
            SELECT id, title, message, created_at, read_at FROM core_notifications
            WHERE """ + " " + SCOPE + (unreadOnly ? " AND read_at IS NULL " : "") +
            " ORDER BY created_at DESC, id DESC LIMIT :limit",
            scope(recipient, project).addValue("limit", Math.max(1, Math.min(limit, 100))),
            (row, unused) -> new Item(row.getString("id"), row.getString("title"), row.getString("message"),
                iso(row.getTimestamp("created_at")), iso(row.getTimestamp("read_at"))));
        return new Page(items, unreadCount(recipient, project));
    }

    @Override
    public long unreadCount(Long recipient, Long project) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM core_notifications WHERE " + SCOPE
            + " AND read_at IS NULL", scope(recipient, project), Long.class);
        return count == null ? 0 : count;
    }

    @Override
    @Transactional
    public void markRead(Long recipient, Long project, Long id) {
        var params = scope(recipient, project).addValue("id", id);
        int updated = jdbc.update("UPDATE core_notifications SET read_at = CURRENT_TIMESTAMP WHERE id = :id AND "
            + SCOPE + " AND read_at IS NULL", params);
        if (updated == 0) {
            Long found = jdbc.queryForObject("SELECT COUNT(*) FROM core_notifications WHERE id = :id AND "
                + SCOPE + " AND read_at IS NOT NULL", params, Long.class);
            if (!Long.valueOf(1).equals(found)) {
                throw new BusinessException("CORE_NOTIFICATION_NOT_FOUND", "通知不存在或无权访问", HttpStatus.NOT_FOUND);
            }
        }
    }

    private static MapSqlParameterSource scope(Long recipient, Long project) {
        return new MapSqlParameterSource("recipient", recipient).addValue("project", Long.toString(project));
    }

    private static String iso(Timestamp value) {
        return value == null ? null : value.toInstant().toString();
    }
}
