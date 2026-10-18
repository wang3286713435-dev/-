package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.Command;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.NotificationType;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class CollaborationMessageNotificationOutbox
    implements MessageNotificationOutboxPort {

    private static final int DIRECT_PRIORITY = 10;
    private static final int MENTION_PRIORITY = 100;
    private static final long DIRECT_MERGE_SECONDS = 60;

    private final MessagingRepository messages;
    private final MessageNotificationOutboxRepository outbox;
    private final Clock clock;

    public CollaborationMessageNotificationOutbox(
        MessagingRepository messages,
        MessageNotificationOutboxRepository outbox,
        Clock clock
    ) {
        this.messages = messages;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Override
    public void register(
        Long projectId,
        Conversation conversation,
        Member sender,
        StoredMessage message,
        List<Member> mentions
    ) {
        Map<Long, Member> uniqueMentions = new LinkedHashMap<>();
        if (mentions != null) {
            mentions.forEach(member -> uniqueMentions.putIfAbsent(member.id(), member));
        }
        if (!uniqueMentions.isEmpty()) {
            uniqueMentions.values().forEach(recipient -> outbox.enqueue(new Command(
                projectId,
                conversation.id(),
                recipient.id(),
                recipient.messagingEpisode(),
                message.id(),
                NotificationType.MENTION,
                null,
                MENTION_PRIORITY,
                clock.instant()
            )));
            return;
        }
        if (conversation.type() != Conversation.Type.DIRECT) {
            return;
        }
        Long recipientId = directRecipient(conversation, sender);
        Member recipient = messages.findActiveInternalMember(projectId, recipientId)
            .filter(candidate -> !Objects.equals(candidate.id(), sender.id()))
            .orElse(null);
        if (recipient == null) {
            return;
        }
        Instant availableAt = clock.instant().plusSeconds(DIRECT_MERGE_SECONDS);
        outbox.enqueue(new Command(
            projectId,
            conversation.id(),
            recipient.id(),
            recipient.messagingEpisode(),
            message.id(),
            NotificationType.DIRECT_MESSAGE,
            directMergeKey(projectId, conversation.id(), recipient),
            DIRECT_PRIORITY,
            availableAt
        ));
    }

    private static Long directRecipient(Conversation conversation, Member sender) {
        if (Objects.equals(conversation.directMemberLowId(), sender.id())) {
            return conversation.directMemberHighId();
        }
        if (Objects.equals(conversation.directMemberHighId(), sender.id())) {
            return conversation.directMemberLowId();
        }
        throw new IllegalStateException("Sender is not part of direct conversation");
    }

    private static String directMergeKey(
        Long projectId,
        Long conversationId,
        Member recipient
    ) {
        return String.join(
            ":",
            "direct",
            Long.toString(projectId),
            Long.toString(conversationId),
            Long.toString(recipient.id()),
            Long.toString(recipient.messagingEpisode())
        );
    }
}
