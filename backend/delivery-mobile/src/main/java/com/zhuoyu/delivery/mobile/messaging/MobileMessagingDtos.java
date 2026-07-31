package com.zhuoyu.delivery.mobile.messaging;

import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationSummary;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.Message;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public final class MobileMessagingDtos {

    private MobileMessagingDtos() {
    }

    @Schema(name = "MobileMessagingProjectSummary")
    public record ProjectSummary(
        String projectId,
        String projectCode,
        String projectName
    ) {
    }

    @Schema(name = "MobileMessagingInboxItem")
    public record InboxItem(
        ProjectSummary project,
        ConversationSummary conversation
    ) {
    }

    @Schema(name = "MobileMessagingInboxResponse")
    public record InboxResponse(
        List<InboxItem> items,
        String nextCursor,
        String incrementalCursor,
        boolean hasMore
    ) {
        public InboxResponse {
            items = List.copyOf(items);
        }
    }

    @Schema(name = "MobileMessagingProjectUnreadSummary")
    public record ProjectUnreadSummary(
        ProjectSummary project,
        long unreadCount,
        long mentionCount
    ) {
    }

    @Schema(name = "MobileMessagingUnreadSummaryResponse")
    public record UnreadSummaryResponse(
        long unreadCount,
        long mentionCount,
        List<ProjectUnreadSummary> projects
    ) {
        public UnreadSummaryResponse {
            projects = List.copyOf(projects);
        }
    }

    @Schema(name = "MobileMessagingMentionItem")
    public record MentionItem(
        ProjectSummary project,
        Message message
    ) {
    }

    @Schema(name = "MobileMessagingMentionPage")
    public record MentionPage(
        List<MentionItem> items,
        String olderCursor,
        String incrementalCursor,
        boolean hasOlder,
        boolean hasMore
    ) {
        public MentionPage {
            items = List.copyOf(items);
        }
    }

    @Schema(name = "MobileMessagingNotificationPreferenceRequest")
    public record NotificationPreferenceRequest(boolean enabled) {
    }

    @Schema(name = "MobileMessagingNotificationStatus")
    public record NotificationStatus(
        boolean enabled,
        NotificationDeliveryState deliveryState,
        String reasonCode
    ) {
    }

    @Schema(name = "MobileNotificationDeliveryState")
    public enum NotificationDeliveryState {
        DISABLED,
        NOT_BOUND,
        READY,
        UNAVAILABLE
    }
}
