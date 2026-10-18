package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryRepository.ClaimedNotification;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryRepository.DeliverySnapshot;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.NotificationType;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcMessageNotificationDeliveryRepository
    implements MessageNotificationDeliveryRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final CollaborationIdentityProperties identityProperties;

    public JdbcMessageNotificationDeliveryRepository(
        NamedParameterJdbcTemplate jdbc,
        CollaborationIdentityProperties identityProperties
    ) {
        this.jdbc = jdbc;
        this.identityProperties = identityProperties;
    }

    @Override
    @Transactional
    public List<ClaimedNotification> claim(
        String leaseOwner,
        Instant now,
        Instant leaseExpiresAt,
        int limit
    ) {
        MapSqlParameterSource params = new MapSqlParameterSource()
            .addValue("leaseOwner", leaseOwner)
            .addValue("now", Timestamp.from(now))
            .addValue("leaseExpiresAt", Timestamp.from(leaseExpiresAt))
            .addValue("limit", Math.max(1, Math.min(100, limit)));
        jdbc.update("""
            UPDATE collab_message_notification_outbox
            SET status = 'PENDING',
                active_merge_key = CASE
                    WHEN notification_type = 'DIRECT_MESSAGE'
                        THEN CONCAT('retry:', public_id)
                    ELSE NULL
                END,
                available_at = :now,
                lease_owner = NULL,
                lease_expires_at = NULL,
                last_error_code = 'LEASE_EXPIRED',
                updated_at = :now
            WHERE status = 'LEASED'
              AND lease_expires_at < :now
            """, params);
        List<ClaimedNotification> candidates = jdbc.query("""
            SELECT id, public_id, attempt_count
            FROM collab_message_notification_outbox
            WHERE status = 'PENDING'
              AND available_at <= :now
            ORDER BY priority DESC, available_at ASC, id ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, params, (resultSet, rowNumber) -> new ClaimedNotification(
                resultSet.getLong("id"),
                resultSet.getString("public_id"),
                resultSet.getInt("attempt_count") + 1,
                leaseOwner
            ));
        for (ClaimedNotification candidate : candidates) {
            int updated = jdbc.update("""
                UPDATE collab_message_notification_outbox
                SET status = 'LEASED',
                    active_merge_key = NULL,
                    lease_owner = :leaseOwner,
                    lease_expires_at = :leaseExpiresAt,
                    attempt_count = attempt_count + 1,
                    updated_at = :now
                WHERE id = :id
                  AND status = 'PENDING'
                """, params.addValue("id", candidate.id()));
            if (updated != 1) {
                throw new IllegalStateException("Notification claim lost its database lock");
            }
        }
        return List.copyOf(candidates);
    }

    @Override
    public Optional<DeliverySnapshot> findDelivery(Long outboxId, String leaseOwner) {
        List<DeliverySnapshot> rows = jdbc.query("""
            SELECT outbox.id,
                   outbox.public_id,
                   outbox.project_id,
                   project.name AS project_name,
                   conversation.public_id AS conversation_public_id,
                   outbox.notification_type,
                   recipient.user_id AS recipient_user_id,
                   sender_user.display_name AS sender_display_name,
                   message.created_at AS occurred_at,
                   COALESCE(preference.enabled, 0) AS preference_enabled,
                   identity_binding.subject_ciphertext,
                   identity_binding.subject_cipher_version
            FROM collab_message_notification_outbox outbox
            JOIN core_projects project
              ON project.id = outbox.project_id
             AND project.deleted = 0
             AND project.status = 'ACTIVE'
            JOIN collab_project_spaces space
              ON space.project_id = outbox.project_id
             AND space.status = 'ACTIVE'
            JOIN collab_conversations conversation
              ON conversation.project_id = outbox.project_id
             AND conversation.id = outbox.conversation_id
             AND conversation.status = 'ACTIVE'
            JOIN collab_project_members recipient
              ON recipient.project_id = outbox.project_id
             AND recipient.id = outbox.recipient_member_id
             AND recipient.member_type = 'INTERNAL'
             AND recipient.status = 'ACTIVE'
             AND recipient.messaging_episode = outbox.recipient_episode
            JOIN core_users recipient_user
              ON recipient_user.id = recipient.user_id
             AND recipient_user.deleted = 0
             AND recipient_user.status = 'ACTIVE'
            JOIN collab_messages message
              ON message.project_id = outbox.project_id
             AND message.id = outbox.latest_message_id
             AND message.conversation_id = outbox.conversation_id
            JOIN collab_project_members sender
              ON sender.project_id = message.project_id
             AND sender.id = message.sender_member_id
            JOIN core_users sender_user
              ON sender_user.id = sender.user_id
            LEFT JOIN collab_conversation_participants participant
              ON participant.project_id = outbox.project_id
             AND participant.conversation_id = outbox.conversation_id
             AND participant.member_id = outbox.recipient_member_id
             AND participant.member_episode = outbox.recipient_episode
             AND participant.status = 'ACTIVE'
            LEFT JOIN collab_mobile_notification_preferences preference
              ON preference.user_id = recipient.user_id
            LEFT JOIN collab_provider_identity_bindings identity_binding
              ON identity_binding.user_id = recipient.user_id
             AND identity_binding.provider = 'WECHAT_MINIPROGRAM'
             AND identity_binding.tenant_key = :tenantKey
             AND identity_binding.status = 'ACTIVE'
            WHERE outbox.id = :outboxId
              AND outbox.status = 'LEASED'
              AND outbox.lease_owner = :leaseOwner
              AND (
                  conversation.conversation_type = 'PROJECT_DISCUSSION'
                  OR participant.id IS NOT NULL
              )
            """, new MapSqlParameterSource()
            .addValue("outboxId", outboxId)
            .addValue("leaseOwner", leaseOwner)
            .addValue("tenantKey", identityProperties.getWechat().getAppId()),
            (resultSet, rowNumber) -> {
                Timestamp occurredAt = resultSet.getTimestamp("occurred_at");
                Number cipherVersion = (Number) resultSet.getObject(
                    "subject_cipher_version"
                );
                return new DeliverySnapshot(
                    resultSet.getLong("id"),
                    resultSet.getString("public_id"),
                    resultSet.getLong("project_id"),
                    resultSet.getString("project_name"),
                    resultSet.getString("conversation_public_id"),
                    NotificationType.valueOf(resultSet.getString("notification_type")),
                    resultSet.getLong("recipient_user_id"),
                    resultSet.getString("sender_display_name"),
                    occurredAt == null ? null : occurredAt.toInstant(),
                    resultSet.getBoolean("preference_enabled"),
                    resultSet.getBytes("subject_ciphertext"),
                    cipherVersion == null ? null : cipherVersion.shortValue()
                );
            });
        return rows.stream().findFirst();
    }

    @Override
    public void markSent(Long outboxId, String leaseOwner, Instant now) {
        transition(outboxId, leaseOwner, "SENT", null, null, now);
    }

    @Override
    public void markCancelled(
        Long outboxId,
        String leaseOwner,
        String errorCode,
        Instant now
    ) {
        transition(outboxId, leaseOwner, "CANCELLED", errorCode, null, now);
    }

    @Override
    public void markUnavailable(
        Long outboxId,
        String leaseOwner,
        String errorCode,
        Instant now
    ) {
        transition(outboxId, leaseOwner, "UNAVAILABLE", errorCode, null, now);
    }

    @Override
    public void markRetry(
        Long outboxId,
        String leaseOwner,
        String errorCode,
        Instant availableAt,
        Instant now
    ) {
        transition(outboxId, leaseOwner, "PENDING", errorCode, availableAt, now);
    }

    @Override
    public void markFailed(
        Long outboxId,
        String leaseOwner,
        String errorCode,
        Instant now
    ) {
        transition(outboxId, leaseOwner, "FAILED", errorCode, null, now);
    }

    private void transition(
        Long outboxId,
        String leaseOwner,
        String status,
        String errorCode,
        Instant availableAt,
        Instant now
    ) {
        jdbc.update("""
            UPDATE collab_message_notification_outbox
            SET status = :status,
                active_merge_key = CASE
                    WHEN :status = 'PENDING'
                     AND notification_type = 'DIRECT_MESSAGE'
                        THEN CONCAT('retry:', public_id)
                    ELSE NULL
                END,
                available_at = COALESCE(:availableAt, available_at),
                lease_owner = NULL,
                lease_expires_at = NULL,
                last_error_code = :errorCode,
                sent_at = CASE WHEN :status = 'SENT' THEN :now ELSE sent_at END,
                updated_at = :now
            WHERE id = :outboxId
              AND status = 'LEASED'
              AND lease_owner = :leaseOwner
            """, new MapSqlParameterSource()
            .addValue("status", status)
            .addValue("availableAt", availableAt == null ? null : Timestamp.from(availableAt))
            .addValue("errorCode", sanitizeErrorCode(errorCode))
            .addValue("now", Timestamp.from(now))
            .addValue("outboxId", outboxId)
            .addValue("leaseOwner", leaseOwner));
    }

    private static String sanitizeErrorCode(String errorCode) {
        if (errorCode == null || errorCode.isBlank()) {
            return null;
        }
        String normalized = errorCode.replaceAll("[^A-Z0-9_\\-]", "_");
        return normalized.substring(0, Math.min(96, normalized.length()));
    }
}
