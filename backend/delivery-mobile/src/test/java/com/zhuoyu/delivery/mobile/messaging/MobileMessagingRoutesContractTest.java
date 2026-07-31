package com.zhuoyu.delivery.mobile.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MobileMessagingRoutesContractTest {

    @Test
    void freezes_mobile_session_messaging_routes() {
        assertThat(MobileMessagingRoutes.INBOX)
            .isEqualTo("/api/mobile/v1/messaging/inbox");
        assertThat(MobileMessagingRoutes.UNREAD_SUMMARY)
            .isEqualTo("/api/mobile/v1/messaging/unread-summary");
        assertThat(MobileMessagingRoutes.MENTIONS)
            .isEqualTo("/api/mobile/v1/messaging/mentions/me");
        assertThat(MobileMessagingRoutes.PROJECT_CONVERSATIONS)
            .isEqualTo("/api/mobile/v1/projects/{projectId}/conversations");
        assertThat(MobileMessagingRoutes.PROJECT_DIRECT_CONVERSATIONS)
            .isEqualTo("/api/mobile/v1/projects/{projectId}/direct-conversations");
        assertThat(MobileMessagingRoutes.PROJECT_MESSAGES)
            .isEqualTo("/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages");
        assertThat(MobileMessagingRoutes.PROJECT_READ_POSITION)
            .isEqualTo("/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/read-position");
        assertThat(MobileMessagingRoutes.PROJECT_MENTION_CANDIDATES)
            .isEqualTo("/api/mobile/v1/projects/{projectId}/mention-candidates");
        assertThat(MobileMessagingRoutes.NOTIFICATION_PREFERENCE)
            .isEqualTo("/api/mobile/v1/messaging/notification-preference");
    }
}
