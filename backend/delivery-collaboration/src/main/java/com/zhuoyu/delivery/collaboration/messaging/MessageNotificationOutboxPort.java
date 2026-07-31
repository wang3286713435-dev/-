package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import java.util.List;

@FunctionalInterface
public interface MessageNotificationOutboxPort {

    void register(
        Long projectId,
        Conversation conversation,
        Member sender,
        StoredMessage message,
        List<Member> mentions
    );

    static MessageNotificationOutboxPort noop() {
        return (projectId, conversation, sender, message, mentions) -> {
        };
    }
}
