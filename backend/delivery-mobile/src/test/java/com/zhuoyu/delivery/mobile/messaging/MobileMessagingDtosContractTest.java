package com.zhuoyu.delivery.mobile.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MobileMessagingDtosContractTest {

    @Test
    void cross_project_contract_exposes_only_project_summary_and_opaque_messaging_resources() {
        assertThat(recordComponents(MobileMessagingDtos.ProjectSummary.class))
            .containsExactly("projectId", "projectCode", "projectName");
        assertThat(recordComponents(MobileMessagingDtos.InboxItem.class))
            .containsExactly("project", "conversation");
        assertThat(recordComponents(MobileMessagingDtos.InboxResponse.class))
            .containsExactly("items", "nextCursor", "incrementalCursor", "hasMore");
        assertThat(recordComponents(MobileMessagingDtos.UnreadSummaryResponse.class))
            .containsExactly("unreadCount", "mentionCount", "projects");
        assertThat(recordComponents(MobileMessagingDtos.MentionItem.class))
            .containsExactly("project", "message");
        assertThat(recordComponents(MobileMessagingDtos.MentionPage.class))
            .containsExactly("items", "olderCursor", "incrementalCursor", "hasOlder", "hasMore");
    }

    @Test
    void notification_contract_never_contains_message_body_or_provider_identity() {
        assertThat(recordComponents(MobileMessagingDtos.NotificationPreferenceRequest.class))
            .containsExactly("enabled");
        assertThat(recordComponents(MobileMessagingDtos.NotificationStatus.class))
            .containsExactly("enabled", "deliveryState", "reasonCode");
        assertThat(Arrays.stream(MobileMessagingDtos.NotificationStatus.class.getRecordComponents())
            .map(component -> component.getName()))
            .doesNotContain("text", "body", "openId", "phoneNumber", "templateId", "token");
    }

    private static String[] recordComponents(Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
            .map(component -> component.getName())
            .toArray(String[]::new);
    }
}
