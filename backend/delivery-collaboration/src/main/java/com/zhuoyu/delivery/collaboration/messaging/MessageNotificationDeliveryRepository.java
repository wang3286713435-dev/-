package com.zhuoyu.delivery.collaboration.messaging;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MessageNotificationDeliveryRepository {

    List<ClaimedNotification> claim(
        String leaseOwner,
        Instant now,
        Instant leaseExpiresAt,
        int limit
    );

    Optional<DeliverySnapshot> findDelivery(Long outboxId, String leaseOwner);

    void markSent(Long outboxId, String leaseOwner, Instant now);

    void markCancelled(
        Long outboxId,
        String leaseOwner,
        String errorCode,
        Instant now
    );

    void markUnavailable(
        Long outboxId,
        String leaseOwner,
        String errorCode,
        Instant now
    );

    void markRetry(
        Long outboxId,
        String leaseOwner,
        String errorCode,
        Instant availableAt,
        Instant now
    );

    void markFailed(
        Long outboxId,
        String leaseOwner,
        String errorCode,
        Instant now
    );

    record ClaimedNotification(
        Long id,
        String publicId,
        int attemptCount,
        String leaseOwner
    ) {
    }

    record DeliverySnapshot(
        Long id,
        String publicId,
        Long projectId,
        String projectName,
        String conversationPublicId,
        MessageNotificationOutboxRepository.NotificationType notificationType,
        Long recipientUserId,
        String senderDisplayName,
        Instant occurredAt,
        boolean preferenceEnabled,
        byte[] subjectCiphertext,
        Short subjectCipherVersion
    ) {
        public DeliverySnapshot {
            subjectCiphertext = subjectCiphertext == null
                ? null
                : subjectCiphertext.clone();
        }

        @Override
        public byte[] subjectCiphertext() {
            return subjectCiphertext == null ? null : subjectCiphertext.clone();
        }
    }
}
