package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

final class MessagingAuditDetails {

    private static final Pattern CONVERSATION_PUBLIC_ID =
        Pattern.compile("cnv_[0-9a-f]{32}");

    private MessagingAuditDetails() {
    }

    static ProjectAuditService.ChangeDetails send(
        Clock clock,
        String conversationPublicId,
        StoredMessage message,
        String result
    ) {
        Map<String, Object> after = new LinkedHashMap<>();
        if (isConversationPublicId(conversationPublicId)) {
            after.put("conversationPublicId", conversationPublicId.trim());
        }
        if (message != null) {
            after.put("messagePublicId", message.publicId());
        }
        after.put("result", result);
        after.put("occurredAt", clock.instant().toString());
        return new ProjectAuditService.ChangeDetails(
            Map.of(),
            after,
            null,
            "COLLABORATION_MESSAGING"
        );
    }

    static boolean isConversationPublicId(String value) {
        return value != null
            && CONVERSATION_PUBLIC_ID.matcher(value.trim()).matches();
    }
}
