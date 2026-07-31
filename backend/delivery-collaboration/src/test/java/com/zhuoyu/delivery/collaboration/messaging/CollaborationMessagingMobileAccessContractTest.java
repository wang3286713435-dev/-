package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThatNoException;

import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageRequest;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import org.junit.jupiter.api.Test;

class CollaborationMessagingMobileAccessContractTest {

    @Test
    void exposes_context_bound_operations_without_a_web_workspace_token() {
        assertMethod(
            "listConversationsWithContext",
            Long.class,
            WorkspaceAccessContext.class,
            String.class,
            String.class,
            int.class
        );
        assertMethod(
            "openDirectConversationWithContext",
            Long.class,
            WorkspaceAccessContext.class,
            DirectConversationRequest.class
        );
        assertMethod(
            "getUnreadSummaryWithContext",
            Long.class,
            WorkspaceAccessContext.class
        );
        assertMethod(
            "listMessagesWithContext",
            Long.class,
            String.class,
            WorkspaceAccessContext.class,
            String.class,
            String.class,
            int.class
        );
        assertMethod(
            "sendMessageWithContext",
            Long.class,
            String.class,
            WorkspaceAccessContext.class,
            SendMessageRequest.class
        );
        assertMethod(
            "updateReadPositionWithContext",
            Long.class,
            String.class,
            WorkspaceAccessContext.class,
            ReadPositionRequest.class
        );
        assertMethod(
            "listMentionsWithContext",
            Long.class,
            WorkspaceAccessContext.class,
            String.class,
            String.class,
            int.class
        );
        assertMethod(
            "listMentionCandidatesWithContext",
            Long.class,
            WorkspaceAccessContext.class,
            String.class,
            int.class
        );
    }

    private static void assertMethod(String name, Class<?>... parameterTypes) {
        assertThatNoException().isThrownBy(
            () -> CollaborationMessagingService.class.getMethod(name, parameterTypes)
        );
    }
}
