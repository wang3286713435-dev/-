package com.zhuoyu.delivery.collaboration.messaging;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcMessageNotificationOutboxRepository
    implements MessageNotificationOutboxRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final MessagingPublicIdGenerator publicIds;

    public JdbcMessageNotificationOutboxRepository(
        NamedParameterJdbcTemplate jdbc,
        MessagingPublicIdGenerator publicIds
    ) {
        this.jdbc = jdbc;
        this.publicIds = publicIds;
    }

    @Override
    public void enqueue(Command command) {
        if (sourceExists(command)) {
            return;
        }
        if (command.type() == NotificationType.DIRECT_MESSAGE) {
            releaseExpiredMergeKey(command);
            Optional<Long> mergeTarget = findMergeTarget(command);
            if (mergeTarget.isPresent()) {
                merge(mergeTarget.orElseThrow(), command);
                insertSource(mergeTarget.orElseThrow(), command);
                return;
            }
        }
        Long outboxId;
        try {
            outboxId = insertOutbox(command);
        } catch (DuplicateKeyException exception) {
            if (command.type() != NotificationType.DIRECT_MESSAGE) {
                throw exception;
            }
            Long mergeTarget = findMergeTarget(command).orElseThrow(() -> exception);
            merge(mergeTarget, command);
            insertSource(mergeTarget, command);
            return;
        }
        insertSource(outboxId, command);
    }

    private void releaseExpiredMergeKey(Command command) {
        jdbc.update("""
            UPDATE collab_message_notification_outbox
            SET active_merge_key = CONCAT('closed:', public_id),
                updated_at = CURRENT_TIMESTAMP(6)
            WHERE active_merge_key = :mergeKey
              AND notification_type = 'DIRECT_MESSAGE'
              AND status = 'PENDING'
              AND merge_until < CURRENT_TIMESTAMP(6)
            """, params(command));
    }

    private boolean sourceExists(Command command) {
        List<Long> rows = jdbc.query("""
            SELECT outbox_id
            FROM collab_message_notification_sources
            WHERE project_id = :projectId
              AND message_id = :messageId
              AND recipient_member_id = :recipientMemberId
              AND notification_type = :notificationType
            """, params(command), (resultSet, rowNumber) -> resultSet.getLong("outbox_id"));
        return !rows.isEmpty();
    }

    private Optional<Long> findMergeTarget(Command command) {
        List<Long> rows = jdbc.query("""
            SELECT id
            FROM collab_message_notification_outbox
            WHERE active_merge_key = :mergeKey
              AND notification_type = 'DIRECT_MESSAGE'
              AND status = 'PENDING'
              AND merge_until >= CURRENT_TIMESTAMP(6)
            FOR UPDATE
            """, params(command), (resultSet, rowNumber) -> resultSet.getLong("id"));
        return rows.stream().findFirst();
    }

    private void merge(Long outboxId, Command command) {
        int updated = jdbc.update("""
            UPDATE collab_message_notification_outbox
            SET message_count = message_count + 1,
                latest_message_id = :messageId,
                updated_at = CURRENT_TIMESTAMP(6)
            WHERE id = :outboxId
              AND active_merge_key = :mergeKey
              AND status = 'PENDING'
            """, params(command).addValue("outboxId", outboxId));
        if (updated != 1) {
            throw new IllegalStateException("Notification merge target is no longer pending");
        }
    }

    private Long insertOutbox(Command command) {
        var keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO collab_message_notification_outbox (
                public_id, project_id, conversation_id,
                recipient_member_id, recipient_episode,
                notification_type, active_merge_key, message_count,
                latest_message_id, priority, status,
                available_at, merge_until
            ) VALUES (
                :publicId, :projectId, :conversationId,
                :recipientMemberId, :recipientEpisode,
                :notificationType, :mergeKey, 1,
                :messageId, :priority, 'PENDING',
                :availableAt, :mergeUntil
            )
            """, params(command)
            .addValue("publicId", publicIds.notificationId())
            .addValue("mergeUntil", command.type() == NotificationType.DIRECT_MESSAGE
                ? Timestamp.from(command.availableAt())
                : null),
            keyHolder,
            new String[]{"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("Notification outbox key was not generated");
        }
        return key.longValue();
    }

    private void insertSource(Long outboxId, Command command) {
        jdbc.update("""
            INSERT INTO collab_message_notification_sources (
                outbox_id, project_id, message_id,
                recipient_member_id, notification_type
            ) VALUES (
                :outboxId, :projectId, :messageId,
                :recipientMemberId, :notificationType
            )
            """, params(command).addValue("outboxId", outboxId));
    }

    private static MapSqlParameterSource params(Command command) {
        return new MapSqlParameterSource()
            .addValue("projectId", command.projectId())
            .addValue("conversationId", command.conversationId())
            .addValue("recipientMemberId", command.recipientMemberId())
            .addValue("recipientEpisode", command.recipientEpisode())
            .addValue("messageId", command.sourceMessageId())
            .addValue("notificationType", command.type().name())
            .addValue("mergeKey", command.mergeKey())
            .addValue("priority", command.priority())
            .addValue("availableAt", Timestamp.from(command.availableAt()));
    }
}
