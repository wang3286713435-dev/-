package com.zhuoyu.delivery.collaboration.messaging.datahub;

import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationSummary;
import java.util.List;

public final class DataHubMessagingDtos {

    private DataHubMessagingDtos() {
    }

    public record ProjectSummary(Long projectId, String projectCode, String projectName) {
    }

    public record InboxItem(ProjectSummary project, ConversationSummary conversation) {
    }

    public record InboxResponse(
        List<InboxItem> items,
        String nextCursor,
        boolean hasMore
    ) {
        public InboxResponse {
            items = List.copyOf(items);
        }
    }

    public record UnreadSummary(long unreadCount, long mentionCount) {
    }
}
