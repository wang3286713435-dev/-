package com.zhuoyu.delivery.collaboration.messaging;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.Command;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.NotificationType;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CollaborationMessageNotificationOutboxTest {

    private static final Long PROJECT_ID = 503L;
    private static final Instant NOW = Instant.parse("2026-07-31T09:00:00Z");

    @Test
    void ordinaryProjectDiscussionDoesNotCreateNotification() {
        MessagingRepository messages = mock(MessagingRepository.class);
        MessageNotificationOutboxRepository outbox =
            mock(MessageNotificationOutboxRepository.class);
        var service = service(messages, outbox);

        service.register(PROJECT_ID, discussion(), sender(), message(), List.of());

        verify(outbox, never()).enqueue(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void ordinaryDirectMessageTargetsOnlyTheCounterpartAndUsesMergeWindow() {
        MessagingRepository messages = mock(MessagingRepository.class);
        MessageNotificationOutboxRepository outbox =
            mock(MessageNotificationOutboxRepository.class);
        Member recipient = recipient();
        when(messages.findActiveInternalMember(PROJECT_ID, recipient.id()))
            .thenReturn(Optional.of(recipient));
        var service = service(messages, outbox);

        service.register(PROJECT_ID, direct(), sender(), message(), List.of());

        verify(outbox).enqueue(new Command(
            PROJECT_ID,
            direct().id(),
            recipient.id(),
            recipient.messagingEpisode(),
            message().id(),
            NotificationType.DIRECT_MESSAGE,
            "direct:503:92:22:7",
            10,
            NOW.plusSeconds(60)
        ));
    }

    @Test
    void mentionIsHighPriorityAndSuppressesOrdinaryDirectNotification() {
        MessagingRepository messages = mock(MessagingRepository.class);
        MessageNotificationOutboxRepository outbox =
            mock(MessageNotificationOutboxRepository.class);
        Member recipient = recipient();
        var service = service(messages, outbox);

        service.register(PROJECT_ID, direct(), sender(), message(), List.of(recipient));

        verify(outbox).enqueue(new Command(
            PROJECT_ID,
            direct().id(),
            recipient.id(),
            recipient.messagingEpisode(),
            message().id(),
            NotificationType.MENTION,
            null,
            100,
            NOW
        ));
        verify(messages, never()).findActiveInternalMember(PROJECT_ID, recipient.id());
    }

    private static CollaborationMessageNotificationOutbox service(
        MessagingRepository messages,
        MessageNotificationOutboxRepository outbox
    ) {
        return new CollaborationMessageNotificationOutbox(
            messages,
            outbox,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    private static Conversation discussion() {
        return new Conversation(
            91L,
            "cnv_0123456789abcdef0123456789abcdef",
            Conversation.Type.PROJECT_DISCUSSION,
            3,
            null,
            null
        );
    }

    private static Conversation direct() {
        return new Conversation(
            92L,
            "cnv_1123456789abcdef0123456789abcdef",
            Conversation.Type.DIRECT,
            3,
            11L,
            22L
        );
    }

    private static Member sender() {
        return new Member(
            11L,
            "mbr_0123456789abcdef0123456789abcdef",
            101L,
            "发送人",
            5,
            NOW.minusSeconds(300)
        );
    }

    private static Member recipient() {
        return new Member(
            22L,
            "mbr_1123456789abcdef0123456789abcdef",
            102L,
            "接收人",
            7,
            NOW.minusSeconds(200)
        );
    }

    private static StoredMessage message() {
        return new StoredMessage(
            301L,
            "msg_0123456789abcdef0123456789abcdef",
            direct().publicId(),
            sender(),
            "device:message-1",
            "a".repeat(64),
            "正文不得进入发件箱",
            3,
            NOW,
            List.of()
        );
    }
}
