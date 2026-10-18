package com.zhuoyu.delivery.collaboration.messaging;

import java.time.Instant;

public interface MessageNotificationOutboxRepository {

    void enqueue(Command command);

    record Command(
        Long projectId,
        Long conversationId,
        Long recipientMemberId,
        long recipientEpisode,
        Long sourceMessageId,
        NotificationType type,
        String mergeKey,
        int priority,
        Instant availableAt
    ) {
    }

    enum NotificationType {
        DIRECT_MESSAGE,
        MENTION
    }
}
