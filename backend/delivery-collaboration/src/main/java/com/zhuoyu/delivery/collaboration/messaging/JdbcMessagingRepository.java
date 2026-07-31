package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ConversationView;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedParticipant;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.MentionedMessage;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.MessageDirection;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ReadPosition;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcMessagingRepository implements MessagingRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final MessagingPublicIdGenerator publicIds;

    public JdbcMessagingRepository(
        NamedParameterJdbcTemplate jdbc,
        MessagingPublicIdGenerator publicIds
    ) {
        this.jdbc = jdbc;
        this.publicIds = publicIds;
    }

    @Override
    public Member ensureActiveInternalMember(Long projectId, Long memberId) {
        jdbc.update("""
            UPDATE collab_project_members
            SET public_id = :publicId
            WHERE project_id = :projectId
              AND id = :memberId
              AND public_id IS NULL
              AND member_type = 'INTERNAL'
              AND status = 'ACTIVE'
            """, params(projectId)
            .addValue("memberId", memberId)
            .addValue("publicId", publicIds.memberId()));
        return findActiveInternalMember(projectId, memberId)
            .orElseThrow(MessagingMemberUnavailableException::new);
    }

    private void reconcileLegacyAuthorizationDrift(Long projectId, Long memberId) {
        jdbc.update("""
            UPDATE collab_project_members
            SET messaging_episode = messaging_episode + 1,
                messaging_episode_started_at = CURRENT_TIMESTAMP(6),
                messaging_episode_auth_version = auth_version
            WHERE project_id = :projectId
              AND id = :memberId
              AND member_type = 'INTERNAL'
              AND status = 'ACTIVE'
              AND messaging_episode_auth_version <> auth_version
            """, params(projectId).addValue("memberId", memberId));
    }

    private void reconcileLegacyAuthorizationDrift(Long projectId, String memberPublicId) {
        jdbc.update("""
            UPDATE collab_project_members
            SET messaging_episode = messaging_episode + 1,
                messaging_episode_started_at = CURRENT_TIMESTAMP(6),
                messaging_episode_auth_version = auth_version
            WHERE project_id = :projectId
              AND public_id = :memberPublicId
              AND member_type = 'INTERNAL'
              AND status = 'ACTIVE'
              AND messaging_episode_auth_version <> auth_version
            """, params(projectId).addValue("memberPublicId", memberPublicId));
    }

    @Override
    public Optional<Member> findActiveInternalMember(Long projectId, Long memberId) {
        return findInternalMemberById(projectId, memberId, ProjectLedgerState.ACTIVE);
    }

    @Override
    public Optional<Member> findActiveInternalMemberSnapshot(Long projectId, Long memberId) {
        return queryInternalMemberById(
            projectId,
            memberId,
            ProjectLedgerState.ACTIVE,
            false
        );
    }

    @Override
    public Optional<Member> findLockedActiveInternalMember(Long projectId, Long memberId) {
        return queryInternalMemberById(projectId, memberId, ProjectLedgerState.ACTIVE);
    }

    @Override
    public Optional<Member> findArchivedInternalMember(Long projectId, Long memberId) {
        return findInternalMemberById(projectId, memberId, ProjectLedgerState.ARCHIVED);
    }

    @Override
    public Optional<Member> findActiveInternalMember(Long projectId, String memberPublicId) {
        reconcileLegacyAuthorizationDrift(projectId, memberPublicId);
        return findActiveInternalMemberSnapshot(projectId, memberPublicId)
            .filter(member -> hasCurrentMessagingAuthorization(projectId, member.id()));
    }

    @Override
    public Optional<Member> findActiveInternalMemberSnapshot(
        Long projectId,
        String memberPublicId
    ) {
        return jdbc.query("""
            SELECT member.id, member.public_id, member.user_id, employee_user.display_name,
                   member.messaging_episode, member.messaging_episode_started_at
            FROM collab_project_members member
            JOIN core_users employee_user
              ON employee_user.id = member.user_id
             AND employee_user.status = 'ACTIVE'
            JOIN core_projects project ON project.id = member.project_id
                AND project.deleted = 0 AND project.status = 'ACTIVE'
            JOIN collab_project_spaces space ON space.project_id = member.project_id
                AND space.status = 'ACTIVE'
            WHERE member.project_id = :projectId
              AND member.public_id = :memberPublicId
              AND member.member_type = 'INTERNAL'
              AND member.status = 'ACTIVE'
            """, params(projectId).addValue("memberPublicId", memberPublicId),
            JdbcMessagingRepository::mapMember).stream().findFirst();
    }

    private boolean hasCurrentMessagingAuthorization(Long projectId, Long memberId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_project_members
            WHERE project_id = :projectId
              AND id = :memberId
              AND messaging_episode_auth_version = auth_version
            """, params(projectId).addValue("memberId", memberId), Integer.class);
        return count != null && count == 1;
    }

    @Override
    public int assignMissingActiveInternalMemberPublicIds(Long projectId) {
        return jdbc.update("""
            UPDATE collab_project_members
            SET public_id = CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16))))
            WHERE project_id = :projectId
              AND public_id IS NULL
              AND member_type = 'INTERNAL'
              AND status = 'ACTIVE'
            """, params(projectId));
    }

    @Override
    public List<Member> listActiveInternalMembers(
        Long projectId,
        Long excludingMemberId,
        String normalizedQuery,
        int limit
    ) {
        assignMissingActiveInternalMemberPublicIds(projectId);
        return jdbc.query("""
            SELECT member.id, member.public_id, member.user_id, employee_user.display_name,
                   member.messaging_episode, member.messaging_episode_started_at
            FROM collab_project_members member
            JOIN core_users employee_user
              ON employee_user.id = member.user_id
             AND employee_user.status = 'ACTIVE'
            JOIN core_projects project ON project.id = member.project_id
                AND project.deleted = 0 AND project.status = 'ACTIVE'
            JOIN collab_project_spaces space ON space.project_id = member.project_id
                AND space.status = 'ACTIVE'
            WHERE member.project_id = :projectId
              AND member.id <> :excludingMemberId
              AND member.public_id IS NOT NULL
              AND member.member_type = 'INTERNAL'
              AND member.status = 'ACTIVE'
              AND member.messaging_episode_auth_version = member.auth_version
              AND (:query = '' OR LOCATE(:query, LOWER(employee_user.display_name)) > 0)
            ORDER BY employee_user.display_name, member.id
            LIMIT :limit
            """, params(projectId)
            .addValue("excludingMemberId", excludingMemberId)
            .addValue("query", normalizedQuery)
            .addValue("limit", limit),
            JdbcMessagingRepository::mapMember);
    }

    @Override
    public void ensureProjectDiscussion(Long projectId, Long creatorMemberId) {
        jdbc.update("""
            INSERT IGNORE INTO collab_conversations (
                public_id, project_id, conversation_type, discussion_marker,
                status, created_by_member_id
            )
            SELECT :publicId, member.project_id, 'PROJECT_DISCUSSION', 1,
                   'ACTIVE', member.id
            FROM collab_project_members member
            JOIN core_projects project ON project.id = member.project_id
                AND project.deleted = 0 AND project.status = 'ACTIVE'
            JOIN collab_project_spaces space ON space.project_id = member.project_id
                AND space.status = 'ACTIVE'
            WHERE member.project_id = :projectId
              AND member.id = :creatorMemberId
              AND member.member_type = 'INTERNAL'
              AND member.status = 'ACTIVE'
            """, params(projectId)
            .addValue("creatorMemberId", creatorMemberId)
            .addValue("publicId", publicIds.conversationId()));
    }

    @Override
    public Optional<Conversation> findProjectDiscussion(Long projectId) {
        return findProjectDiscussion(projectId, ProjectLedgerState.ACTIVE);
    }

    @Override
    public Optional<Conversation> findArchivedProjectDiscussion(Long projectId) {
        return findProjectDiscussion(projectId, ProjectLedgerState.ARCHIVED);
    }

    private Optional<Conversation> findProjectDiscussion(
        Long projectId,
        ProjectLedgerState projectState
    ) {
        return jdbc.query(conversationSelect(projectState) + """
            WHERE conversation.project_id = :projectId
              AND conversation.conversation_type = 'PROJECT_DISCUSSION'
              AND conversation.discussion_marker = 1
              AND conversation.status = 'ACTIVE'
            """, params(projectId), JdbcMessagingRepository::mapConversation)
            .stream().findFirst();
    }

    @Override
    public Conversation openDirect(Long projectId, Member actor, Member target) {
        long low = Math.min(actor.id(), target.id());
        long high = Math.max(actor.id(), target.id());
        jdbc.update("""
            INSERT IGNORE INTO collab_conversations (
                public_id, project_id, conversation_type,
                direct_member_low_id, direct_member_high_id,
                status, created_by_member_id
            ) VALUES (
                :publicId, :projectId, 'DIRECT', :lowMemberId, :highMemberId,
                'ACTIVE', :actorMemberId
            )
            """, params(projectId)
            .addValue("publicId", publicIds.conversationId())
            .addValue("lowMemberId", low)
            .addValue("highMemberId", high)
            .addValue("actorMemberId", actor.id()));
        Conversation conversation = jdbc.query(lockedConversationSelect() + """
            WHERE conversation.project_id = :projectId
              AND conversation.conversation_type = 'DIRECT'
              AND conversation.direct_member_low_id = :lowMemberId
              AND conversation.direct_member_high_id = :highMemberId
              AND conversation.status = 'ACTIVE'
            FOR UPDATE
            """, params(projectId)
            .addValue("lowMemberId", low)
            .addValue("highMemberId", high), JdbcMessagingRepository::mapConversation)
            .stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Direct conversation initialization failed"));
        List<Member> orderedMembers = List.of(actor, target).stream()
            .sorted(java.util.Comparator.comparing(Member::id))
            .toList();
        lockActiveParticipantsInOrder(
            projectId,
            conversation.id(),
            orderedMembers.stream().map(Member::id).toList()
        );
        orderedMembers.forEach(member -> upsertParticipant(projectId, conversation, member));
        return conversation;
    }

    @Override
    public Optional<Conversation> findLockedDirectConversation(
        Long projectId,
        String conversationPublicId,
        Long lowMemberId,
        Long highMemberId
    ) {
        return jdbc.query(lockedConversationSelect() + """
            WHERE conversation.project_id = :projectId
              AND conversation.public_id = :conversationPublicId
              AND conversation.conversation_type = 'DIRECT'
              AND conversation.direct_member_low_id = :lowMemberId
              AND conversation.direct_member_high_id = :highMemberId
              AND conversation.status = 'ACTIVE'
            FOR UPDATE
            """, params(projectId)
            .addValue("conversationPublicId", conversationPublicId)
            .addValue("lowMemberId", lowMemberId)
            .addValue("highMemberId", highMemberId),
            JdbcMessagingRepository::mapConversation).stream().findFirst();
    }

    @Override
    public Optional<Conversation> findVisibleConversation(
        Long projectId,
        String conversationPublicId,
        Member actor
    ) {
        return findVisibleConversation(
            projectId,
            conversationPublicId,
            actor,
            ProjectLedgerState.ACTIVE
        );
    }

    @Override
    public boolean isCurrentActorDirectConversation(
        Long projectId,
        String conversationPublicId,
        Member actor
    ) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(1)
            FROM collab_conversations conversation
            JOIN core_projects project
              ON project.id = conversation.project_id
             AND project.deleted = 0
             AND project.status = 'ACTIVE'
             AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN collab_project_spaces space
              ON space.project_id = conversation.project_id
             AND space.status = 'ACTIVE'
            JOIN collab_project_members member
              ON member.project_id = conversation.project_id
             AND member.id = :actorMemberId
             AND member.user_id = :actorUserId
             AND member.member_type = 'INTERNAL'
             AND member.status = 'ACTIVE'
             AND member.messaging_episode = :actorEpisode
            JOIN collab_conversation_participants participant
              ON participant.project_id = conversation.project_id
             AND participant.conversation_id = conversation.id
             AND participant.member_id = member.id
             AND participant.member_episode = member.messaging_episode
             AND participant.status = 'ACTIVE'
            WHERE conversation.project_id = :projectId
              AND conversation.public_id = :conversationPublicId
              AND conversation.conversation_type = 'DIRECT'
              AND conversation.status = 'ACTIVE'
            """, params(projectId)
            .addValue("conversationPublicId", conversationPublicId)
            .addValue("actorMemberId", actor.id())
            .addValue("actorUserId", actor.userId())
            .addValue("actorEpisode", actor.messagingEpisode()), Integer.class);
        return count != null && count == 1;
    }

    @Override
    public Optional<Conversation> findVisibleArchivedConversation(
        Long projectId,
        String conversationPublicId,
        Member actor
    ) {
        return findVisibleConversation(
            projectId,
            conversationPublicId,
            actor,
            ProjectLedgerState.ARCHIVED
        );
    }

    private Optional<Conversation> findVisibleConversation(
        Long projectId,
        String conversationPublicId,
        Member actor,
        ProjectLedgerState projectState
    ) {
        return jdbc.query(conversationSelect(projectState) + visibleConversationWhere() + """
              AND conversation.public_id = :conversationPublicId
            """, visibilityParams(projectId, actor)
            .addValue("conversationPublicId", conversationPublicId),
            JdbcMessagingRepository::mapConversation).stream().findFirst();
    }

    @Override
    public ConversationView describeVisibleConversation(
        Long projectId,
        Conversation conversation,
        Member actor
    ) {
        Conversation visible = findVisibleConversation(projectId, conversation.publicId(), actor)
            .orElseThrow(() -> new IllegalStateException("Conversation is not visible"));
        StoredMessage last = findLastMessage(projectId, visible, actor).orElse(null);
        return new ConversationView(
            visible,
            findCounterpart(projectId, visible, actor).orElse(null),
            last,
            countUnread(projectId, visible, actor, false),
            countUnread(projectId, visible, actor, true),
            last == null ? 0L : last.id()
        );
    }

    @Override
    public List<ConversationView> listVisibleConversations(
        Long projectId,
        Member actor,
        boolean incrementalMode,
        long beforeConversationId,
        long afterMessageId,
        int limit
    ) {
        return listVisibleConversations(
            projectId,
            actor,
            incrementalMode,
            beforeConversationId,
            afterMessageId,
            limit,
            ProjectLedgerState.ACTIVE
        );
    }

    @Override
    public List<ConversationView> listVisibleArchivedConversations(
        Long projectId,
        Member actor,
        boolean incrementalMode,
        long beforeConversationId,
        long afterMessageId,
        int limit
    ) {
        return listVisibleConversations(
            projectId,
            actor,
            incrementalMode,
            beforeConversationId,
            afterMessageId,
            limit,
            ProjectLedgerState.ARCHIVED
        );
    }

    private List<ConversationView> listVisibleConversations(
        Long projectId,
        Member actor,
        boolean incrementalMode,
        long beforeConversationId,
        long afterMessageId,
        int limit,
        ProjectLedgerState projectState
    ) {
        String pagePredicate = !incrementalMode && beforeConversationId > 0
            ? " AND conversation.id < :beforeConversationId "
            : "";
        String incrementalPredicate = incrementalMode
            ? " HAVING MAX(message.id) > :afterMessageId "
            : "";
        String ordering = incrementalMode
            ? " ORDER BY cursor_position ASC, conversation.id ASC "
            : " ORDER BY conversation.id DESC ";
        List<ConversationRow> rows = jdbc.query("""
            SELECT conversation.id, conversation.public_id,
                   conversation.conversation_type, conversation.last_sequence,
                   conversation.direct_member_low_id,
                   conversation.direct_member_high_id,
                   COALESCE(MAX(message.id), 0) AS cursor_position
            FROM collab_conversations conversation
            JOIN core_projects project ON project.id = conversation.project_id
                AND """ + projectStatePredicate(projectState) + """
            JOIN collab_project_spaces space ON space.project_id = conversation.project_id
                AND space.status = 'ACTIVE'
            LEFT JOIN collab_messages message ON message.project_id = conversation.project_id
                AND message.conversation_id = conversation.id
                AND """ + visibleMessagePredicate() + """
            WHERE conversation.project_id = :projectId
              AND conversation.status = 'ACTIVE'
            """ + pagePredicate + """
              AND (
                    conversation.conversation_type = 'PROJECT_DISCUSSION'
                    OR (
                        EXISTS (
                            SELECT 1 FROM collab_conversation_participants participant
                            WHERE participant.project_id = conversation.project_id
                              AND participant.conversation_id = conversation.id
                              AND participant.member_id = :actorMemberId
                              AND participant.member_episode = :actorEpisode
                              AND participant.status = 'ACTIVE'
                        )
                        AND EXISTS (
                            SELECT 1
                            FROM collab_conversation_participants other_participant
                            JOIN collab_project_members other_member
                              ON other_member.project_id = other_participant.project_id
                             AND other_member.id = other_participant.member_id
                             AND other_member.member_type = 'INTERNAL'
                             AND other_member.status = 'ACTIVE'
                             AND other_member.messaging_episode_auth_version = other_member.auth_version
                             AND other_member.messaging_episode = other_participant.member_episode
                            WHERE other_participant.project_id = conversation.project_id
                              AND other_participant.conversation_id = conversation.id
                              AND other_participant.member_id <> :actorMemberId
                              AND other_participant.status = 'ACTIVE'
                        )
                    )
              )
            GROUP BY conversation.id, conversation.public_id,
                     conversation.conversation_type, conversation.last_sequence,
                     conversation.direct_member_low_id,
                     conversation.direct_member_high_id,
                     conversation.last_message_at, conversation.created_at
            """ + incrementalPredicate + ordering + " LIMIT :limit",
            visibilityParams(projectId, actor)
            .addValue("beforeConversationId", beforeConversationId)
            .addValue("afterMessageId", afterMessageId)
            .addValue("limit", limit), (rs, rowNum) -> new ConversationRow(
                mapConversation(rs, rowNum),
                rs.getLong("cursor_position")
            ));
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> conversationIds = rows.stream()
            .map(row -> row.conversation().id())
            .toList();
        Map<Long, Member> counterparts = findCounterparts(projectId, actor, conversationIds);
        Map<String, StoredMessage> lastMessages = findLastMessages(
            projectId,
            actor,
            conversationIds
        );
        Map<Long, UnreadCounts> unreadCounts = countUnreadByConversation(
            projectId,
            actor,
            conversationIds
        );
        List<ConversationView> views = new ArrayList<>(rows.size());
        for (ConversationRow row : rows) {
            Conversation conversation = row.conversation();
            StoredMessage lastMessage = lastMessages.get(conversation.publicId());
            UnreadCounts counts = unreadCounts.getOrDefault(
                conversation.id(),
                UnreadCounts.EMPTY
            );
            views.add(new ConversationView(
                conversation,
                counterparts.get(conversation.id()),
                lastMessage,
                counts.unread(),
                counts.mentions(),
                row.cursorPosition()
            ));
        }
        return List.copyOf(views);
    }

    @Override
    public long maxVisibleMessageId(Long projectId, Member actor) {
        return maxVisibleMessageId(projectId, actor, ProjectLedgerState.ACTIVE);
    }

    @Override
    public long maxVisibleArchivedMessageId(Long projectId, Member actor) {
        return maxVisibleMessageId(projectId, actor, ProjectLedgerState.ARCHIVED);
    }

    @Override
    public UnreadSummary countUnreadSummary(Long projectId, Member actor) {
        return countUnreadSummary(projectId, actor, ProjectLedgerState.ACTIVE);
    }

    @Override
    public UnreadSummary countArchivedUnreadSummary(Long projectId, Member actor) {
        return countUnreadSummary(projectId, actor, ProjectLedgerState.ARCHIVED);
    }

    private UnreadSummary countUnreadSummary(
        Long projectId,
        Member actor,
        ProjectLedgerState projectState
    ) {
        return jdbc.queryForObject("""
            SELECT COALESCE(SUM(CASE
                       WHEN message.id IS NOT NULL
                        AND message.sender_member_id <> :actorMemberId
                        AND message.sequence > GREATEST(
                            COALESCE(position.last_read_sequence, 0),
                            CASE WHEN conversation.conversation_type = 'DIRECT'
                                 THEN COALESCE(participant.joined_sequence, 0)
                                 ELSE 0 END
                        )
                        AND (
                            (
                                conversation.conversation_type = 'PROJECT_DISCUSSION'
                                AND message.created_at >= :episodeStartedAt
                            )
                            OR (
                                conversation.conversation_type = 'DIRECT'
                                AND participant.status = 'ACTIVE'
                                AND participant.member_episode = :actorEpisode
                                AND message.sequence > participant.joined_sequence
                            )
                        )
                       THEN 1 ELSE 0 END), 0) AS unread_count,
                   COALESCE(SUM(CASE
                       WHEN own_mention.message_id IS NOT NULL
                        AND message.sender_member_id <> :actorMemberId
                        AND message.sequence > GREATEST(
                            COALESCE(position.last_read_sequence, 0),
                            CASE WHEN conversation.conversation_type = 'DIRECT'
                                 THEN COALESCE(participant.joined_sequence, 0)
                                 ELSE 0 END
                        )
                        AND (
                            (
                                conversation.conversation_type = 'PROJECT_DISCUSSION'
                                AND message.created_at >= :episodeStartedAt
                            )
                            OR (
                                conversation.conversation_type = 'DIRECT'
                                AND participant.status = 'ACTIVE'
                                AND participant.member_episode = :actorEpisode
                                AND message.sequence > participant.joined_sequence
                            )
                        )
                       THEN 1 ELSE 0 END), 0) AS mention_count
            FROM collab_conversations conversation
            JOIN core_projects project ON project.id = conversation.project_id
                AND """ + projectStatePredicate(projectState) + """
            JOIN collab_project_spaces space ON space.project_id = conversation.project_id
                AND space.status = 'ACTIVE'
            LEFT JOIN collab_messages message
              ON message.project_id = conversation.project_id
             AND message.conversation_id = conversation.id
            LEFT JOIN collab_conversation_read_positions position
              ON position.project_id = conversation.project_id
             AND position.conversation_id = conversation.id
             AND position.member_id = :actorMemberId
             AND position.member_episode = :actorEpisode
            LEFT JOIN collab_conversation_participants participant
              ON participant.project_id = conversation.project_id
             AND participant.conversation_id = conversation.id
             AND participant.member_id = :actorMemberId
             AND participant.member_episode = :actorEpisode
             AND participant.status = 'ACTIVE'
            LEFT JOIN collab_message_mentions own_mention
              ON own_mention.project_id = message.project_id
             AND own_mention.message_id = message.id
             AND own_mention.conversation_id = message.conversation_id
             AND own_mention.mentioned_member_id = :actorMemberId
            WHERE conversation.project_id = :projectId
              AND conversation.status = 'ACTIVE'
              AND (
                    conversation.conversation_type = 'PROJECT_DISCUSSION'
                    OR (
                        participant.id IS NOT NULL
                        AND EXISTS (
                            SELECT 1
                            FROM collab_conversation_participants other_participant
                            JOIN collab_project_members other_member
                              ON other_member.project_id = other_participant.project_id
                             AND other_member.id = other_participant.member_id
                             AND other_member.member_type = 'INTERNAL'
                             AND other_member.status = 'ACTIVE'
                             AND other_member.messaging_episode_auth_version = other_member.auth_version
                             AND other_member.messaging_episode = other_participant.member_episode
                            WHERE other_participant.project_id = conversation.project_id
                              AND other_participant.conversation_id = conversation.id
                              AND other_participant.member_id <> :actorMemberId
                              AND other_participant.status = 'ACTIVE'
                        )
                    )
              )
            """, visibilityParams(projectId, actor), (rs, rowNum) -> new UnreadSummary(
                rs.getLong("unread_count"),
                rs.getLong("mention_count")
            ));
    }

    private long maxVisibleMessageId(
        Long projectId,
        Member actor,
        ProjectLedgerState projectState
    ) {
        Long value = jdbc.queryForObject("""
            SELECT COALESCE(MAX(message.id), 0)
            FROM collab_messages message
            JOIN collab_conversations conversation
              ON conversation.project_id = message.project_id
             AND conversation.id = message.conversation_id
            JOIN core_projects project ON project.id = conversation.project_id
                AND """ + projectStatePredicate(projectState) + """
            JOIN collab_project_spaces space ON space.project_id = conversation.project_id
                AND space.status = 'ACTIVE'
            WHERE conversation.project_id = :projectId
              AND conversation.status = 'ACTIVE'
              AND """ + visibleMessagePredicate() + """
              AND (
                    conversation.conversation_type = 'PROJECT_DISCUSSION'
                    OR EXISTS (
                        SELECT 1 FROM collab_conversation_participants participant
                        WHERE participant.project_id = conversation.project_id
                          AND participant.conversation_id = conversation.id
                          AND participant.member_id = :actorMemberId
                          AND participant.member_episode = :actorEpisode
                          AND participant.status = 'ACTIVE'
                    )
              )
            """, visibilityParams(projectId, actor), Long.class);
        return value == null ? 0L : value;
    }

    @Override
    public Optional<StoredMessage> findIdempotentMessage(
        Long projectId,
        Long conversationId,
        Member sender,
        String clientMessageKey
    ) {
        return queryMessages(messageSelect() + """
            WHERE message.project_id = :projectId
              AND message.conversation_id = :conversationId
              AND message.sender_member_id = :senderMemberId
              AND message.sender_episode = :senderEpisode
              AND message.client_message_key = :clientMessageKey
            """, params(projectId)
            .addValue("conversationId", conversationId)
            .addValue("senderMemberId", sender.id())
            .addValue("senderEpisode", sender.messagingEpisode())
            .addValue("clientMessageKey", clientMessageKey)).stream().findFirst();
    }

    @Override
    public List<Long> lockCoreUsersInOrder(List<Long> userIds) {
        List<Long> normalized = normalizeIds(userIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
            SELECT id
            FROM core_users
            WHERE id IN (:userIds)
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource("userIds", normalized),
            (rs, rowNum) -> rs.getLong("id"));
    }

    @Override
    public List<LockedMember> lockInternalMembersInOrder(
        Long projectId,
        List<Long> memberIds
    ) {
        List<Long> normalized = normalizeIds(memberIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
            SELECT id, auth_version
            FROM collab_project_members
            WHERE project_id = :projectId
              AND id IN (:memberIds)
              AND member_type = 'INTERNAL'
            ORDER BY id
            FOR UPDATE
            """, params(projectId).addValue("memberIds", normalized),
            (rs, rowNum) -> new LockedMember(
                rs.getLong("id"),
                rs.getLong("auth_version")
            ));
    }

    @Override
    public List<LockedParticipant> lockActiveParticipantsInOrder(
        Long projectId,
        Long conversationId,
        List<Long> memberIds
    ) {
        List<Long> normalized = normalizeIds(memberIds);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
            SELECT member_id, member_episode
            FROM collab_conversation_participants
            WHERE project_id = :projectId
              AND conversation_id = :conversationId
              AND member_id IN (:memberIds)
              AND status = 'ACTIVE'
            ORDER BY member_id
            FOR UPDATE
            """, params(projectId)
            .addValue("conversationId", conversationId)
            .addValue("memberIds", normalized),
            (rs, rowNum) -> new LockedParticipant(
                rs.getLong("member_id"),
                rs.getLong("member_episode")
            ));
    }

    @Override
    public int countMessagesInWindow(Long projectId, Member sender, int windowSeconds) {
        if (windowSeconds <= 0) {
            throw new IllegalArgumentException("windowSeconds must be positive");
        }
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_messages
            WHERE project_id = :projectId
              AND sender_member_id = :memberId
              AND created_at >= TIMESTAMPADD(
                  SECOND,
                  :windowOffsetSeconds,
                  CURRENT_TIMESTAMP(6)
              )
            """, params(projectId)
            .addValue("memberId", sender.id())
            .addValue("windowOffsetSeconds", -windowSeconds), Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public SequenceReservation reserveNextSequence(Long projectId, Long conversationId) {
        int updated = jdbc.update("""
            UPDATE collab_conversations
            SET last_sequence = last_sequence + 1,
                last_message_at = CURRENT_TIMESTAMP(6)
            WHERE project_id = :projectId
              AND id = :conversationId
              AND status = 'ACTIVE'
            """, params(projectId)
            .addValue("conversationId", conversationId));
        if (updated != 1) {
            throw new IllegalStateException("Conversation sequence reservation failed");
        }
        return jdbc.query("""
            SELECT last_sequence, last_message_at
            FROM collab_conversations
            WHERE project_id = :projectId AND id = :conversationId
            """, params(projectId).addValue("conversationId", conversationId),
            (rs, rowNum) -> new SequenceReservation(
                rs.getLong("last_sequence"),
                rs.getTimestamp("last_message_at").toInstant()
            )).stream().findFirst().orElseThrow();
    }

    @Override
    public StoredMessage insertMessage(
        Long projectId,
        Conversation conversation,
        Member sender,
        String messagePublicId,
        String clientMessageKey,
        String requestDigest,
        String body,
        SequenceReservation reservation,
        List<Member> mentions
    ) {
        jdbc.update("""
            INSERT INTO collab_messages (
                public_id, project_id, conversation_id, sender_member_id,
                sender_episode,
                client_message_key, request_digest, message_type,
                body_text, sequence, created_at
            ) VALUES (
                :publicId, :projectId, :conversationId, :senderMemberId,
                :senderEpisode,
                :clientMessageKey, :requestDigest, 'TEXT',
                :body, :sequence, :createdAt
            )
            """, params(projectId)
            .addValue("publicId", messagePublicId)
            .addValue("conversationId", conversation.id())
            .addValue("senderMemberId", sender.id())
            .addValue("senderEpisode", sender.messagingEpisode())
            .addValue("clientMessageKey", clientMessageKey)
            .addValue("requestDigest", requestDigest)
            .addValue("body", body)
            .addValue("sequence", reservation.sequence())
            .addValue("createdAt", reservation.createdAt()));
        StoredMessage message = findIdempotentMessage(
            projectId,
            conversation.id(),
            sender,
            clientMessageKey
        ).orElseThrow(() -> new IllegalStateException("Message insert failed"));
        for (Member mention : mentions) {
            jdbc.update("""
                INSERT INTO collab_message_mentions (
                    project_id, message_id, conversation_id,
                    mentioned_member_id, created_at
                ) VALUES (
                    :projectId, :messageId, :conversationId,
                    :mentionedMemberId, :createdAt
                )
                """, params(projectId)
                .addValue("messageId", message.id())
                .addValue("conversationId", conversation.id())
                .addValue("mentionedMemberId", mention.id())
                .addValue("createdAt", reservation.createdAt()));
        }
        return new StoredMessage(
            message.id(),
            message.publicId(),
            message.conversationPublicId(),
            message.sender(),
            message.clientMessageKey(),
            message.requestDigest(),
            message.body(),
            message.sequence(),
            message.createdAt(),
            mentions.stream().map(Member::publicId).toList()
        );
    }

    @Override
    public List<StoredMessage> listMessages(
        Long projectId,
        Conversation conversation,
        Member actor,
        MessageDirection direction,
        Long sequence,
        int limit
    ) {
        String comparison = switch (direction) {
            case LATEST -> "";
            case BEFORE -> " AND message.sequence < :sequence ";
            case AFTER -> " AND message.sequence > :sequence ";
        };
        String ordering = direction == MessageDirection.AFTER
            ? " ORDER BY message.sequence ASC "
            : " ORDER BY message.sequence DESC ";
        MapSqlParameterSource parameters = visibilityParams(projectId, actor)
            .addValue("conversationId", conversation.id())
            .addValue("sequence", sequence)
            .addValue("limit", limit);
        List<StoredMessage> messages = queryMessages(messageSelect() + """
            WHERE message.project_id = :projectId
              AND message.conversation_id = :conversationId
              AND """ + visibleMessagePredicate() + """
            """ + comparison + ordering + " LIMIT :limit", parameters);
        if (direction != MessageDirection.AFTER) {
            messages = new ArrayList<>(messages.reversed());
        }
        return List.copyOf(messages);
    }

    @Override
    public boolean hasMessageBefore(
        Long projectId,
        Conversation conversation,
        Member actor,
        long sequence
    ) {
        return messageExists(projectId, conversation, actor, "message.sequence < :sequence", sequence);
    }

    @Override
    public boolean hasMessageAfter(
        Long projectId,
        Conversation conversation,
        Member actor,
        long sequence
    ) {
        return messageExists(projectId, conversation, actor, "message.sequence > :sequence", sequence);
    }

    @Override
    public Optional<StoredMessage> findMessageByPublicId(
        Long projectId,
        Conversation conversation,
        Member actor,
        String messagePublicId
    ) {
        return queryMessages(messageSelect() + """
            WHERE message.project_id = :projectId
              AND message.conversation_id = :conversationId
              AND message.public_id = :messagePublicId
              AND """ + visibleMessagePredicate() + """
            """, visibilityParams(projectId, actor)
            .addValue("conversationId", conversation.id())
            .addValue("messagePublicId", messagePublicId)).stream().findFirst();
    }

    @Override
    public ReadPosition advanceReadPosition(
        Long projectId,
        Conversation conversation,
        Member actor,
        StoredMessage requested,
        Instant readAt
    ) {
        jdbc.update("""
            INSERT INTO collab_conversation_read_positions (
                project_id, conversation_id, member_id, member_episode,
                last_read_sequence, read_at
            ) VALUES (
                :projectId, :conversationId, :memberId, :memberEpisode,
                :lastReadSequence, :readAt
            )
            ON DUPLICATE KEY UPDATE
                last_read_sequence = IF(
                    member_episode = VALUES(member_episode),
                    GREATEST(last_read_sequence, VALUES(last_read_sequence)),
                    VALUES(last_read_sequence)
                ),
                member_episode = VALUES(member_episode),
                read_at = VALUES(read_at)
            """, visibilityParams(projectId, actor)
            .addValue("conversationId", conversation.id())
            .addValue("memberId", actor.id())
            .addValue("memberEpisode", actor.messagingEpisode())
            .addValue("lastReadSequence", requested.sequence())
            .addValue("readAt", readAt));
        PositionRow position = jdbc.query("""
            SELECT position.last_read_sequence, position.read_at
            FROM collab_conversation_read_positions position
            WHERE position.project_id = :projectId
              AND position.conversation_id = :conversationId
              AND position.member_id = :memberId
              AND position.member_episode = :memberEpisode
            """, visibilityParams(projectId, actor)
            .addValue("conversationId", conversation.id())
            .addValue("memberId", actor.id())
            .addValue("memberEpisode", actor.messagingEpisode()),
            (rs, rowNum) -> new PositionRow(
                rs.getLong("last_read_sequence"),
                rs.getTimestamp("read_at").toInstant()
            )).stream().findFirst().orElseThrow();
        StoredMessage actual = queryMessages(messageSelect() + """
            WHERE message.project_id = :projectId
              AND message.conversation_id = :conversationId
              AND message.sequence = :sequence
            """, params(projectId)
            .addValue("conversationId", conversation.id())
            .addValue("sequence", position.sequence())).stream().findFirst().orElseThrow();
        return new ReadPosition(actual, position.sequence(), position.readAt());
    }

    @Override
    public List<MentionedMessage> listMentions(
        Long projectId,
        Member actor,
        MessageDirection direction,
        Long messageId,
        int limit
    ) {
        String predicate = switch (direction) {
            case LATEST -> "";
            case BEFORE -> " AND message.id < :messageId ";
            case AFTER -> " AND message.id > :messageId ";
        };
        String order = direction == MessageDirection.AFTER
            ? " ORDER BY message.id ASC "
            : " ORDER BY message.id DESC ";
        List<StoredMessage> rows = queryMessages(messageSelect() + """
            JOIN collab_message_mentions own_mention
              ON own_mention.project_id = message.project_id
             AND own_mention.message_id = message.id
             AND own_mention.conversation_id = message.conversation_id
             AND own_mention.mentioned_member_id = :actorMemberId
            WHERE message.project_id = :projectId
              AND message.sender_member_id <> :actorMemberId
              AND """ + visibleMessagePredicate() + """
            """ + predicate + order + " LIMIT :limit", visibilityParams(projectId, actor)
            .addValue("messageId", messageId)
            .addValue("limit", limit));
        if (direction != MessageDirection.AFTER) {
            rows = new ArrayList<>(rows.reversed());
        }
        return rows.stream().map(message -> new MentionedMessage(message.id(), message)).toList();
    }

    private Optional<Member> findInternalMemberById(
        Long projectId,
        Long memberId,
        ProjectLedgerState projectState
    ) {
        reconcileLegacyAuthorizationDrift(projectId, memberId);
        return queryInternalMemberById(projectId, memberId, projectState);
    }

    private Optional<Member> queryInternalMemberById(
        Long projectId,
        Long memberId,
        ProjectLedgerState projectState
    ) {
        return queryInternalMemberById(projectId, memberId, projectState, true);
    }

    private Optional<Member> queryInternalMemberById(
        Long projectId,
        Long memberId,
        ProjectLedgerState projectState,
        boolean requireCurrentAuthorization
    ) {
        String authorizationPredicate = requireCurrentAuthorization
            ? " AND member.messaging_episode_auth_version = member.auth_version\n"
            : "";
        return jdbc.query("""
            SELECT member.id, member.public_id, member.user_id, employee_user.display_name,
                   member.messaging_episode, member.messaging_episode_started_at
            FROM collab_project_members member
            JOIN core_users employee_user
              ON employee_user.id = member.user_id
             AND employee_user.status = 'ACTIVE'
            JOIN core_projects project ON project.id = member.project_id
                AND """ + projectStatePredicate(projectState) + """
            JOIN collab_project_spaces space ON space.project_id = member.project_id
                AND space.status = 'ACTIVE'
            WHERE member.project_id = :projectId
              AND member.id = :memberId
              AND member.public_id IS NOT NULL
              AND member.member_type = 'INTERNAL'
              AND member.status = 'ACTIVE'
            """ + authorizationPredicate + """
            """, params(projectId).addValue("memberId", memberId),
            JdbcMessagingRepository::mapMember).stream().findFirst();
    }

    private void upsertParticipant(Long projectId, Conversation conversation, Member member) {
        jdbc.update("""
            INSERT INTO collab_conversation_participants (
                project_id, conversation_id, member_id, member_episode,
                joined_sequence, status, joined_at, left_at
            ) VALUES (
                :projectId, :conversationId, :memberId, :memberEpisode,
                :joinedSequence, 'ACTIVE', CURRENT_TIMESTAMP(6), NULL
            )
            ON DUPLICATE KEY UPDATE
                joined_sequence = IF(
                    member_episode = VALUES(member_episode),
                    joined_sequence,
                    VALUES(joined_sequence)
                ),
                joined_at = IF(
                    member_episode = VALUES(member_episode),
                    joined_at,
                    VALUES(joined_at)
                ),
                member_episode = VALUES(member_episode),
                status = 'ACTIVE',
                left_at = NULL
            """, params(projectId)
            .addValue("conversationId", conversation.id())
            .addValue("memberId", member.id())
            .addValue("memberEpisode", member.messagingEpisode())
            .addValue("joinedSequence", conversation.lastSequence()));
    }

    private Optional<Member> findCounterpart(Long projectId, Conversation conversation, Member actor) {
        if (conversation.type() != Conversation.Type.DIRECT) {
            return Optional.empty();
        }
        Long counterpartId = actor.id().equals(conversation.directMemberLowId())
            ? conversation.directMemberHighId()
            : conversation.directMemberLowId();
        return findActiveInternalMember(projectId, counterpartId);
    }

    private Map<Long, Member> findCounterparts(
        Long projectId,
        Member actor,
        List<Long> conversationIds
    ) {
        List<CounterpartRow> rows = jdbc.query("""
            SELECT conversation.id AS conversation_id,
                   member.id, member.public_id, member.user_id, counterpart_user.display_name,
                   member.messaging_episode, member.messaging_episode_started_at
            FROM collab_conversations conversation
            JOIN collab_project_members member
              ON member.project_id = conversation.project_id
             AND member.id = CASE
                 WHEN conversation.direct_member_low_id = :actorMemberId
                 THEN conversation.direct_member_high_id
                 ELSE conversation.direct_member_low_id
             END
             AND member.member_type = 'INTERNAL'
             AND member.status = 'ACTIVE'
             AND member.messaging_episode_auth_version = member.auth_version
            JOIN core_users counterpart_user
              ON counterpart_user.id = member.user_id
             AND counterpart_user.status = 'ACTIVE'
            WHERE conversation.project_id = :projectId
              AND conversation.id IN (:conversationIds)
              AND conversation.conversation_type = 'DIRECT'
              AND conversation.status = 'ACTIVE'
            """, visibilityParams(projectId, actor)
            .addValue("conversationIds", conversationIds),
            (rs, rowNum) -> new CounterpartRow(
                rs.getLong("conversation_id"),
                mapMember(rs, rowNum)
            ));
        Map<Long, Member> counterparts = new HashMap<>();
        rows.forEach(row -> counterparts.put(row.conversationId(), row.member()));
        return counterparts;
    }

    private Map<String, StoredMessage> findLastMessages(
        Long projectId,
        Member actor,
        List<Long> conversationIds
    ) {
        List<StoredMessage> rows = queryMessages(messageSelect() + """
            WHERE message.project_id = :projectId
              AND message.conversation_id IN (:conversationIds)
              AND """ + visibleMessagePredicate() + """
              AND message.sequence = (
                  SELECT MAX(candidate.sequence)
                  FROM collab_messages candidate
                  WHERE candidate.project_id = message.project_id
                    AND candidate.conversation_id = message.conversation_id
                    AND (
                        (
                            conversation.conversation_type = 'PROJECT_DISCUSSION'
                            AND candidate.created_at >= :episodeStartedAt
                        )
                        OR (
                            conversation.conversation_type = 'DIRECT'
                            AND EXISTS (
                                SELECT 1
                                FROM collab_conversation_participants participant
                                WHERE participant.project_id = candidate.project_id
                                  AND participant.conversation_id = candidate.conversation_id
                                  AND participant.member_id = :actorMemberId
                                  AND participant.member_episode = :actorEpisode
                                  AND participant.status = 'ACTIVE'
                                  AND candidate.sequence > participant.joined_sequence
                            )
                        )
                    )
              )
            """, visibilityParams(projectId, actor)
            .addValue("conversationIds", conversationIds));
        Map<String, StoredMessage> messages = new HashMap<>();
        rows.forEach(message -> messages.put(message.conversationPublicId(), message));
        return messages;
    }

    private Map<Long, UnreadCounts> countUnreadByConversation(
        Long projectId,
        Member actor,
        List<Long> conversationIds
    ) {
        List<UnreadCountRow> rows = jdbc.query("""
            SELECT conversation.id AS conversation_id,
                   COALESCE(SUM(CASE
                       WHEN message.id IS NOT NULL
                        AND message.sender_member_id <> :actorMemberId
                        AND message.sequence > GREATEST(
                            COALESCE(position.last_read_sequence, 0),
                            CASE WHEN conversation.conversation_type = 'DIRECT'
                                 THEN COALESCE(participant.joined_sequence, 0)
                                 ELSE 0 END
                        )
                        AND (
                            (
                                conversation.conversation_type = 'PROJECT_DISCUSSION'
                                AND message.created_at >= :episodeStartedAt
                            )
                            OR (
                                conversation.conversation_type = 'DIRECT'
                                AND participant.status = 'ACTIVE'
                                AND participant.member_episode = :actorEpisode
                                AND message.sequence > participant.joined_sequence
                            )
                        )
                       THEN 1 ELSE 0 END), 0) AS unread_count,
                   COALESCE(SUM(CASE
                       WHEN own_mention.message_id IS NOT NULL
                        AND message.sender_member_id <> :actorMemberId
                        AND message.sequence > GREATEST(
                            COALESCE(position.last_read_sequence, 0),
                            CASE WHEN conversation.conversation_type = 'DIRECT'
                                 THEN COALESCE(participant.joined_sequence, 0)
                                 ELSE 0 END
                        )
                        AND (
                            (
                                conversation.conversation_type = 'PROJECT_DISCUSSION'
                                AND message.created_at >= :episodeStartedAt
                            )
                            OR (
                                conversation.conversation_type = 'DIRECT'
                                AND participant.status = 'ACTIVE'
                                AND participant.member_episode = :actorEpisode
                                AND message.sequence > participant.joined_sequence
                            )
                        )
                       THEN 1 ELSE 0 END), 0) AS mention_count
            FROM collab_conversations conversation
            LEFT JOIN collab_messages message
              ON message.project_id = conversation.project_id
             AND message.conversation_id = conversation.id
            LEFT JOIN collab_conversation_read_positions position
              ON position.project_id = conversation.project_id
             AND position.conversation_id = conversation.id
             AND position.member_id = :actorMemberId
             AND position.member_episode = :actorEpisode
            LEFT JOIN collab_conversation_participants participant
              ON participant.project_id = conversation.project_id
             AND participant.conversation_id = conversation.id
             AND participant.member_id = :actorMemberId
             AND participant.member_episode = :actorEpisode
             AND participant.status = 'ACTIVE'
            LEFT JOIN collab_message_mentions own_mention
              ON own_mention.project_id = message.project_id
             AND own_mention.message_id = message.id
             AND own_mention.conversation_id = message.conversation_id
             AND own_mention.mentioned_member_id = :actorMemberId
            WHERE conversation.project_id = :projectId
              AND conversation.id IN (:conversationIds)
              AND conversation.status = 'ACTIVE'
            GROUP BY conversation.id
            """, visibilityParams(projectId, actor)
            .addValue("conversationIds", conversationIds),
            (rs, rowNum) -> new UnreadCountRow(
                rs.getLong("conversation_id"),
                new UnreadCounts(
                    rs.getLong("unread_count"),
                    rs.getLong("mention_count")
                )
            ));
        Map<Long, UnreadCounts> counts = new HashMap<>();
        rows.forEach(row -> counts.put(row.conversationId(), row.counts()));
        return counts;
    }

    private Optional<StoredMessage> findLastMessage(
        Long projectId,
        Conversation conversation,
        Member actor
    ) {
        if (conversation.lastSequence() == 0) {
            return Optional.empty();
        }
        return queryMessages(messageSelect() + """
            WHERE message.project_id = :projectId
              AND message.conversation_id = :conversationId
              AND """ + visibleMessagePredicate() + """
            ORDER BY message.sequence DESC
            LIMIT 1
            """, visibilityParams(projectId, actor)
            .addValue("conversationId", conversation.id())
            .addValue("episodeStartedAt", actor.episodeStartedAt())).stream().findFirst();
    }

    private long countUnread(
        Long projectId,
        Conversation conversation,
        Member actor,
        boolean mentionsOnly
    ) {
        String mentionJoin = mentionsOnly ? """
            JOIN collab_message_mentions own_mention
              ON own_mention.project_id = message.project_id
             AND own_mention.message_id = message.id
             AND own_mention.conversation_id = message.conversation_id
             AND own_mention.mentioned_member_id = :actorMemberId
            """ : "";
        Long count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_messages message
            """ + mentionJoin + """
            LEFT JOIN collab_conversation_read_positions position
              ON position.project_id = message.project_id
             AND position.conversation_id = message.conversation_id
             AND position.member_id = :actorMemberId
             AND position.member_episode = :actorEpisode
            LEFT JOIN collab_conversation_participants participant
              ON participant.project_id = message.project_id
             AND participant.conversation_id = message.conversation_id
             AND participant.member_id = :actorMemberId
             AND participant.member_episode = :actorEpisode
             AND participant.status = 'ACTIVE'
            WHERE message.project_id = :projectId
              AND message.conversation_id = :conversationId
              AND message.sender_member_id <> :actorMemberId
              AND message.sequence > GREATEST(
                    COALESCE(position.last_read_sequence, 0),
                    CASE WHEN :directConversation = 1
                         THEN COALESCE(participant.joined_sequence, 0)
                         ELSE 0 END
              )
              AND (:directConversation = 1 OR message.created_at >= :episodeStartedAt)
            """, visibilityParams(projectId, actor)
            .addValue("conversationId", conversation.id())
            .addValue("directConversation", conversation.type() == Conversation.Type.DIRECT ? 1 : 0)
            .addValue("episodeStartedAt", actor.episodeStartedAt()), Long.class);
        return count == null ? 0L : count;
    }

    private boolean messageExists(
        Long projectId,
        Conversation conversation,
        Member actor,
        String predicate,
        long sequence
    ) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_messages message
            JOIN collab_conversations conversation
              ON conversation.project_id = message.project_id
             AND conversation.id = message.conversation_id
             AND conversation.status = 'ACTIVE'
            WHERE message.project_id = :projectId
              AND message.conversation_id = :conversationId
              AND %s
              AND %s
            """.formatted(predicate, visibleMessagePredicate()), visibilityParams(projectId, actor)
              .addValue("conversationId", conversation.id())
            .addValue("episodeStartedAt", actor.episodeStartedAt())
            .addValue("sequence", sequence), Integer.class);
        return count != null && count > 0;
    }

    private List<StoredMessage> queryMessages(String sql, MapSqlParameterSource parameters) {
        List<MessageRow> rows = jdbc.query(sql, parameters, (rs, rowNum) -> new MessageRow(
            rs.getLong("message_id"),
            rs.getString("message_public_id"),
            rs.getString("conversation_public_id"),
            mapSender(rs),
            rs.getString("client_message_key"),
            rs.getString("request_digest"),
            rs.getString("body_text"),
            rs.getLong("sequence"),
            rs.getTimestamp("created_at").toInstant()
        ));
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, List<String>> mentionsByMessage = new HashMap<>();
        jdbc.query("""
            SELECT mention.message_id, member.public_id
            FROM collab_message_mentions mention
            JOIN collab_project_members member
              ON member.project_id = mention.project_id
             AND member.id = mention.mentioned_member_id
            WHERE mention.project_id = :projectId
              AND mention.message_id IN (:messageIds)
              AND member.public_id IS NOT NULL
            ORDER BY mention.message_id, member.public_id
            """, params(parameters.getValue("projectId"))
            .addValue("messageIds", rows.stream().map(MessageRow::id).toList()),
            (org.springframework.jdbc.core.RowCallbackHandler) rs -> mentionsByMessage.computeIfAbsent(
                rs.getLong("message_id"),
                ignored -> new ArrayList<>()
            ).add(rs.getString("public_id")));
        List<StoredMessage> messages = new ArrayList<>(rows.size());
        for (MessageRow row : rows) {
            messages.add(row.toMessage(mentionsByMessage.getOrDefault(row.id(), List.of())));
        }
        return List.copyOf(messages);
    }

    private static String conversationSelect() {
        return conversationSelect(ProjectLedgerState.ACTIVE);
    }

    private static String lockedConversationSelect() {
        return """
            SELECT conversation.id, conversation.public_id,
                   conversation.conversation_type, conversation.last_sequence,
                   conversation.direct_member_low_id,
                   conversation.direct_member_high_id
            FROM collab_conversations conversation
            """;
    }

    private static String conversationSelect(ProjectLedgerState projectState) {
        return """
            SELECT conversation.id, conversation.public_id,
                   conversation.conversation_type, conversation.last_sequence,
                   conversation.direct_member_low_id,
                   conversation.direct_member_high_id
            FROM collab_conversations conversation
            JOIN core_projects project ON project.id = conversation.project_id
                AND """ + projectStatePredicate(projectState) + """
            JOIN collab_project_spaces space ON space.project_id = conversation.project_id
                AND space.status = 'ACTIVE'
            """;
    }

    private static String projectStatePredicate(ProjectLedgerState projectState) {
        return switch (projectState) {
            case ACTIVE -> " project.deleted = 0 AND project.status = 'ACTIVE'\n";
            case ARCHIVED -> """
                 project.deleted = 1
                AND project.status = 'INACTIVE'
                AND project.asset_status = 'ARCHIVED'
                """;
        };
    }

    private static String visibleConversationWhere() {
        return """
            WHERE conversation.project_id = :projectId
              AND conversation.status = 'ACTIVE'
              AND (
                    conversation.conversation_type = 'PROJECT_DISCUSSION'
                    OR (
                        EXISTS (
                            SELECT 1 FROM collab_conversation_participants participant
                            WHERE participant.project_id = conversation.project_id
                              AND participant.conversation_id = conversation.id
                              AND participant.member_id = :actorMemberId
                              AND participant.member_episode = :actorEpisode
                              AND participant.status = 'ACTIVE'
                        )
                        AND EXISTS (
                            SELECT 1
                            FROM collab_conversation_participants other_participant
                            JOIN collab_project_members other_member
                              ON other_member.project_id = other_participant.project_id
                             AND other_member.id = other_participant.member_id
                             AND other_member.member_type = 'INTERNAL'
                             AND other_member.status = 'ACTIVE'
                             AND other_member.messaging_episode_auth_version = other_member.auth_version
                             AND other_member.messaging_episode = other_participant.member_episode
                            WHERE other_participant.project_id = conversation.project_id
                              AND other_participant.conversation_id = conversation.id
                              AND other_participant.member_id <> :actorMemberId
                              AND other_participant.status = 'ACTIVE'
                        )
                    )
              )
            """;
    }

    private static String messageSelect() {
        return """
            SELECT message.id AS message_id,
                   message.public_id AS message_public_id,
                   conversation.public_id AS conversation_public_id,
                   sender.id AS sender_member_id,
                   sender.public_id AS sender_public_id,
                   sender.user_id AS sender_user_id,
                   sender_user.display_name AS sender_display_name,
                   message.sender_episode AS sender_episode,
                   sender.messaging_episode_started_at AS sender_episode_started_at,
                   message.client_message_key,
                   message.request_digest,
                   message.body_text,
                   message.sequence,
                   message.created_at
            FROM collab_messages message
            JOIN collab_conversations conversation
              ON conversation.project_id = message.project_id
             AND conversation.id = message.conversation_id
             AND conversation.status = 'ACTIVE'
            JOIN collab_project_members sender
              ON sender.project_id = message.project_id
             AND sender.id = message.sender_member_id
            JOIN core_users sender_user ON sender_user.id = sender.user_id
            """;
    }

    private static String visibleMessagePredicate() {
        return """
            (
                (
                    conversation.conversation_type = 'PROJECT_DISCUSSION'
                    AND message.created_at >= :episodeStartedAt
                )
                OR (
                    conversation.conversation_type = 'DIRECT'
                    AND EXISTS (
                        SELECT 1
                        FROM collab_conversation_participants participant
                        WHERE participant.project_id = message.project_id
                          AND participant.conversation_id = message.conversation_id
                          AND participant.member_id = :actorMemberId
                          AND participant.member_episode = :actorEpisode
                          AND participant.status = 'ACTIVE'
                          AND message.sequence > participant.joined_sequence
                    )
                )
            )
            """;
    }

    private static Member mapMember(ResultSet rs, int rowNum) throws SQLException {
        return new Member(
            rs.getLong("id"),
            rs.getString("public_id"),
            rs.getLong("user_id"),
            rs.getString("display_name"),
            rs.getLong("messaging_episode"),
            rs.getTimestamp("messaging_episode_started_at").toInstant()
        );
    }

    private static Member mapSender(ResultSet rs) throws SQLException {
        return new Member(
            rs.getLong("sender_member_id"),
            rs.getString("sender_public_id"),
            rs.getLong("sender_user_id"),
            rs.getString("sender_display_name"),
            rs.getLong("sender_episode"),
            rs.getTimestamp("sender_episode_started_at").toInstant()
        );
    }

    private static Conversation mapConversation(ResultSet rs, int rowNum) throws SQLException {
        return new Conversation(
            rs.getLong("id"),
            rs.getString("public_id"),
            Conversation.Type.valueOf(rs.getString("conversation_type")),
            rs.getLong("last_sequence"),
            (Long) rs.getObject("direct_member_low_id"),
            (Long) rs.getObject("direct_member_high_id")
        );
    }

    private static MapSqlParameterSource params(Object projectId) {
        return new MapSqlParameterSource("projectId", projectId);
    }

    private static List<Long> normalizeIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream()
            .filter(java.util.Objects::nonNull)
            .distinct()
            .sorted()
            .toList();
    }

    private static MapSqlParameterSource visibilityParams(Long projectId, Member actor) {
        return params(projectId)
            .addValue("actorMemberId", actor.id())
            .addValue("actorEpisode", actor.messagingEpisode())
            .addValue("episodeStartedAt", actor.episodeStartedAt());
    }

    private record ConversationRow(Conversation conversation, long cursorPosition) {
    }

    private enum ProjectLedgerState {
        ACTIVE,
        ARCHIVED
    }

    private record CounterpartRow(Long conversationId, Member member) {
    }

    private record UnreadCountRow(Long conversationId, UnreadCounts counts) {
    }

    private record UnreadCounts(long unread, long mentions) {
        private static final UnreadCounts EMPTY = new UnreadCounts(0, 0);
    }

    private record MessageRow(
        Long id,
        String publicId,
        String conversationPublicId,
        Member sender,
        String clientMessageKey,
        String requestDigest,
        String body,
        long sequence,
        Instant createdAt
    ) {
        StoredMessage toMessage(List<String> mentionedMemberPublicIds) {
            return new StoredMessage(
                id,
                publicId,
                conversationPublicId,
                sender,
                clientMessageKey,
                requestDigest,
                body,
                sequence,
                createdAt,
                List.copyOf(mentionedMemberPublicIds)
            );
        }
    }

    private record PositionRow(long sequence, Instant readAt) {
    }
}
