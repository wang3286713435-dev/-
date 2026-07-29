package com.zhuoyu.delivery.collaboration.messaging;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class MessagingDtos {

    private MessagingDtos() {
    }

    public record MemberSummary(String memberId, String displayName) {
    }

    public record Message(
        String messageId,
        String conversationId,
        MemberSummary sender,
        CollaborationMessageType type,
        String text,
        String sequence,
        List<String> mentionedMemberIds,
        Instant createdAt
    ) {
    }

    public record ConversationSummary(
        String conversationId,
        CollaborationConversationType type,
        String title,
        MemberSummary counterpart,
        Message lastMessage,
        long unreadCount,
        long mentionCount,
        String lastSequence
    ) {
    }

    public record ConversationListResponse(
        Long projectId,
        List<ConversationSummary> items,
        String nextCursor,
        String incrementalCursor,
        boolean hasMore
    ) {
    }

    public record DirectConversationRequest(@NotBlank String memberId) {
    }

    public record DirectConversationResponse(
        Long projectId,
        ConversationSummary conversation
    ) {
    }

    public record SendMessageRequest(
        @NotBlank @Size(max = 128) String clientMessageKey,
        @NotNull CollaborationMessageType type,
        @NotNull String text,
        List<@NotBlank String> mentionedMemberIds
    ) {
    }

    public record SendMessageResponse(
        Long projectId,
        String conversationId,
        String clientMessageKey,
        boolean deduplicated,
        Message message
    ) {
    }

    public record MessagePage(
        Long projectId,
        String conversationId,
        List<Message> items,
        String olderCursor,
        String incrementalCursor,
        boolean hasOlder,
        boolean hasMore
    ) {
    }

    public record ReadPositionRequest(@NotBlank String lastReadMessageId) {
    }

    public record ReadPositionResponse(
        Long projectId,
        String conversationId,
        String lastReadMessageId,
        String lastReadSequence,
        Instant readAt
    ) {
    }

    public record UnreadSummaryResponse(
        Long projectId,
        long unreadCount,
        long mentionCount
    ) {
    }

    public record MentionPage(
        Long projectId,
        List<Message> items,
        String olderCursor,
        String incrementalCursor,
        boolean hasOlder,
        boolean hasMore
    ) {
    }

    public record MentionCandidateListResponse(
        Long projectId,
        List<MemberSummary> items
    ) {
    }
}
