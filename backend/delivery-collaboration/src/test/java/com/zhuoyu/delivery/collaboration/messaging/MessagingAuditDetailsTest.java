package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class MessagingAuditDetailsTest {

    @Test
    void preservesValidOpaqueIdsThatContainPhoneLikeDigits() {
        Instant occurredAt = Instant.parse("2026-07-28T10:00:00Z");
        String conversationId = "cnv_aaaa13800138000bbbbbbbbbbbbbbbbb";
        String messageId = "msg_cccc13800138000ddddddddddddddddd";
        var sender = new Member(
            81L,
            "mem_0123456789abcdef0123456789abcdef",
            7L,
            "张三",
            1L,
            occurredAt
        );
        var message = new StoredMessage(
            91L,
            messageId,
            conversationId,
            sender,
            "device-1:message-1",
            "digest",
            "现场已完成",
            1L,
            occurredAt,
            List.of()
        );

        var details = MessagingAuditDetails.send(
            Clock.fixed(occurredAt, ZoneOffset.UTC),
            conversationId,
            message,
            "SENT"
        );

        assertThat(details.after())
            .containsEntry("conversationPublicId", conversationId)
            .containsEntry("messagePublicId", messageId)
            .containsEntry("result", "SENT")
            .containsEntry("occurredAt", occurredAt.toString());
    }
}
