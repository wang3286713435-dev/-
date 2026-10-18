package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CollaborationMessagingControllerContractTest {

    private static final Path CONTROLLER = Path.of(
        "src/main/java/com/zhuoyu/delivery/collaboration/messaging/CollaborationMessagingController.java"
    );

    @Test
    void exposesTheApprovedGateBRoutesAndTheMentionCandidateHelper() throws Exception {
        String source = Files.readString(CONTROLLER);

        assertThat(source)
            .contains("/api/collaboration/projects/{projectId}/conversations\"")
            .contains("/api/collaboration/projects/{projectId}/direct-conversations")
            .contains("/api/collaboration/projects/{projectId}/conversations/{conversationId}/messages")
            .contains("/api/collaboration/projects/{projectId}/conversations/{conversationId}/read-position")
            .contains("/api/collaboration/projects/{projectId}/unread-summary")
            .contains("/api/collaboration/projects/{projectId}/mentions/me")
            .contains("/api/collaboration/projects/{projectId}/mention-candidates")
            .contains("listCollaborationConversations")
            .contains("openCollaborationDirectConversation")
            .contains("listCollaborationMessages")
            .contains("sendCollaborationMessage")
            .contains("updateCollaborationReadPosition")
            .contains("getCollaborationUnreadSummary")
            .contains("listCollaborationMentions")
            .contains("listCollaborationMentionCandidates")
            .contains("String cursor")
            .contains("String beforeCursor")
            .contains("String afterCursor")
            .doesNotContain("/api/collaboration/projects/{projectId}/conversations/direct")
            .doesNotContain("@Valid @RequestBody");
    }
}
