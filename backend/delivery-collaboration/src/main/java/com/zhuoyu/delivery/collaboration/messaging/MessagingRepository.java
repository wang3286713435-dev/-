package com.zhuoyu.delivery.collaboration.messaging;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MessagingRepository {

    Member ensureActiveInternalMember(Long projectId, Long memberId);

    Optional<Member> findActiveInternalMember(Long projectId, Long memberId);

    Optional<Member> findActiveInternalMemberSnapshot(Long projectId, Long memberId);

    Optional<Member> findLockedActiveInternalMember(Long projectId, Long memberId);

    Optional<Member> findArchivedInternalMember(Long projectId, Long memberId);

    Optional<Member> findActiveInternalMember(Long projectId, String memberPublicId);

    Optional<Member> findActiveInternalMemberSnapshot(Long projectId, String memberPublicId);

    int assignMissingActiveInternalMemberPublicIds(Long projectId);

    List<Member> listActiveInternalMembers(
        Long projectId,
        Long excludingMemberId,
        String normalizedQuery,
        int limit
    );

    void ensureProjectDiscussion(Long projectId, Long creatorMemberId);

    Optional<Conversation> findProjectDiscussion(Long projectId);

    Optional<Conversation> findArchivedProjectDiscussion(Long projectId);

    Conversation openDirect(Long projectId, Member actor, Member target);

    Optional<Conversation> findLockedDirectConversation(
        Long projectId,
        String conversationPublicId,
        Long lowMemberId,
        Long highMemberId
    );

    Optional<Conversation> findVisibleConversation(Long projectId, String conversationPublicId, Member actor);

    boolean isCurrentActorDirectConversation(
        Long projectId,
        String conversationPublicId,
        Member actor
    );

    Optional<Conversation> findVisibleArchivedConversation(
        Long projectId,
        String conversationPublicId,
        Member actor
    );

    ConversationView describeVisibleConversation(Long projectId, Conversation conversation, Member actor);

    List<ConversationView> listVisibleConversations(
        Long projectId,
        Member actor,
        boolean incrementalMode,
        long beforeConversationId,
        long afterMessageId,
        int limit
    );

    List<ConversationView> listVisibleArchivedConversations(
        Long projectId,
        Member actor,
        boolean incrementalMode,
        long beforeConversationId,
        long afterMessageId,
        int limit
    );

    long maxVisibleMessageId(Long projectId, Member actor);

    long maxVisibleArchivedMessageId(Long projectId, Member actor);

    UnreadSummary countUnreadSummary(Long projectId, Member actor);

    UnreadSummary countArchivedUnreadSummary(Long projectId, Member actor);

    Optional<StoredMessage> findIdempotentMessage(
        Long projectId,
        Long conversationId,
        Member sender,
        String clientMessageKey
    );

    List<Long> lockCoreUsersInOrder(List<Long> userIds);

    List<LockedMember> lockInternalMembersInOrder(Long projectId, List<Long> memberIds);

    List<LockedParticipant> lockActiveParticipantsInOrder(
        Long projectId,
        Long conversationId,
        List<Long> memberIds
    );

    int countMessagesInWindow(Long projectId, Member sender, int windowSeconds);

    SequenceReservation reserveNextSequence(Long projectId, Long conversationId);

    StoredMessage insertMessage(
        Long projectId,
        Conversation conversation,
        Member sender,
        String messagePublicId,
        String clientMessageKey,
        String requestDigest,
        String body,
        SequenceReservation reservation,
        List<Member> mentions
    );

    List<StoredMessage> listMessages(
        Long projectId,
        Conversation conversation,
        Member actor,
        MessageDirection direction,
        Long sequence,
        int limit
    );

    boolean hasMessageBefore(Long projectId, Conversation conversation, Member actor, long sequence);

    boolean hasMessageAfter(Long projectId, Conversation conversation, Member actor, long sequence);

    Optional<StoredMessage> findMessageByPublicId(
        Long projectId,
        Conversation conversation,
        Member actor,
        String messagePublicId
    );

    ReadPosition advanceReadPosition(
        Long projectId,
        Conversation conversation,
        Member actor,
        StoredMessage requested,
        Instant readAt
    );

    List<MentionedMessage> listMentions(
        Long projectId,
        Member actor,
        MessageDirection direction,
        Long messageId,
        int limit
    );

    record Member(
        Long id,
        String publicId,
        Long userId,
        String displayName,
        long messagingEpisode,
        Instant episodeStartedAt
    ) {
    }

    record LockedMember(Long memberId, long authVersion) {
    }

    record LockedParticipant(Long memberId, long memberEpisode) {
    }

    record Conversation(
        Long id,
        String publicId,
        Type type,
        long lastSequence,
        Long directMemberLowId,
        Long directMemberHighId
    ) {
        public enum Type {
            PROJECT_DISCUSSION,
            DIRECT
        }
    }

    record StoredMessage(
        Long id,
        String publicId,
        String conversationPublicId,
        Member sender,
        String clientMessageKey,
        String requestDigest,
        String body,
        long sequence,
        Instant createdAt,
        List<String> mentionedMemberPublicIds
    ) {
    }

    record ConversationView(
        Conversation conversation,
        Member counterpart,
        StoredMessage lastMessage,
        long unreadCount,
        long mentionCount,
        long cursorPosition
    ) {
    }

    record ReadPosition(
        StoredMessage message,
        long lastReadSequence,
        Instant readAt
    ) {
    }

    record MentionedMessage(long cursorPosition, StoredMessage message) {
    }

    record UnreadSummary(long unreadCount, long mentionCount) {
    }

    record SequenceReservation(long sequence, Instant createdAt) {
    }

    enum MessageDirection {
        LATEST,
        BEFORE,
        AFTER
    }
}
