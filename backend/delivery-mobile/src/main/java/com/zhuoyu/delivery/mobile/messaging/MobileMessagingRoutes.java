package com.zhuoyu.delivery.mobile.messaging;

public final class MobileMessagingRoutes {

    public static final String INBOX = "/api/mobile/v1/messaging/inbox";
    public static final String UNREAD_SUMMARY = "/api/mobile/v1/messaging/unread-summary";
    public static final String MENTIONS = "/api/mobile/v1/messaging/mentions/me";
    public static final String NOTIFICATION_PREFERENCE =
        "/api/mobile/v1/messaging/notification-preference";
    public static final String PROJECT_CONVERSATIONS =
        "/api/mobile/v1/projects/{projectId}/conversations";
    public static final String PROJECT_DIRECT_CONVERSATIONS =
        "/api/mobile/v1/projects/{projectId}/direct-conversations";
    public static final String PROJECT_MESSAGES =
        "/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages";
    public static final String PROJECT_READ_POSITION =
        "/api/mobile/v1/projects/{projectId}/conversations/{conversationId}/read-position";
    public static final String PROJECT_MENTION_CANDIDATES =
        "/api/mobile/v1/projects/{projectId}/mention-candidates";

    private MobileMessagingRoutes() {
    }
}
