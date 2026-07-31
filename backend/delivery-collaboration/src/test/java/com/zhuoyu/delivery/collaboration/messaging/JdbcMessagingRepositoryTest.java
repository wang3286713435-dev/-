package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.MessageDirection;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public class JdbcMessagingRepositoryTest {

    private static final long PROJECT_ID = 503L;
    private static final long ACTOR_ID = 21L;
    private static final Instant EPISODE_STARTED_AT = Instant.parse("2026-07-28T00:00:00Z");

    private NamedParameterJdbcTemplate jdbc;
    private JdbcMessagingRepository repository;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbc = spy(new NamedParameterJdbcTemplate(dataSource));
        createSchema(jdbc);
        jdbc.getJdbcTemplate().update(
            "INSERT INTO core_projects (id, deleted, status) VALUES (503, 0, 'ACTIVE')"
        );
        jdbc.getJdbcTemplate().update(
            "INSERT INTO collab_project_spaces (project_id, status) VALUES (503, 'ACTIVE')"
        );
        insertMember(ACTOR_ID, 7L, actorPublicId(), "张工", 2L, EPISODE_STARTED_AT);
        repository = new JdbcMessagingRepository(jdbc, mock(MessagingPublicIdGenerator.class));
        clearInvocations(jdbc);
    }

    @Test
    void assignsEveryMissingActiveInternalMemberPublicIdWithOneProjectUpdate() {
        insertMember(22L, 8L, null, "李工", 1L, EPISODE_STARTED_AT);
        insertMember(23L, 9L, null, "王工", 1L, EPISODE_STARTED_AT);
        String existingPublicId = "mbr_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        insertMember(24L, 10L, existingPublicId, "赵工", 1L, EPISODE_STARTED_AT);
        clearInvocations(jdbc);

        int assigned = repository.assignMissingActiveInternalMemberPublicIds(PROJECT_ID);

        assertThat(assigned).isEqualTo(2);
        assertThat(updateCallCount()).isEqualTo(1L);
        assertThat(sqlCallCount()).isZero();
        assertThat(jdbc.queryForList("""
            SELECT public_id
            FROM collab_project_members
            WHERE project_id = :projectId AND id IN (22, 23)
            ORDER BY id
            """, new MapSqlParameterSource("projectId", PROJECT_ID), String.class))
            .hasSize(2)
            .allSatisfy(publicId -> assertThat(publicId)
                .matches("mbr_[0-9a-f]{32}"))
            .doesNotHaveDuplicates();
        assertThat(jdbc.queryForObject("""
            SELECT public_id
            FROM collab_project_members
            WHERE project_id = :projectId AND id = 24
            """, new MapSqlParameterSource("projectId", PROJECT_ID), String.class))
            .isEqualTo(existingPublicId);
    }

    @Test
    void memberDirectoryUsesOneBatchAssignmentThenOneRead() {
        insertMember(22L, 8L, null, "李工", 1L, EPISODE_STARTED_AT);
        insertMember(23L, 9L, null, "王工", 1L, EPISODE_STARTED_AT);
        clearInvocations(jdbc);

        var members = repository.listActiveInternalMembers(
            PROJECT_ID,
            ACTOR_ID,
            "",
            50
        );

        assertThat(members).extracting(Member::displayName)
            .containsExactly("李工", "王工");
        assertThat(updateCallCount()).isEqualTo(1L);
        assertThat(sqlCallCount()).isEqualTo(1L);
    }

    @Test
    void batchAssignmentLeavesExternalDisabledAndOtherProjectMembersUntouched() {
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_project_members (
                id, public_id, project_id, user_id, member_type, status,
                auth_version, messaging_episode, messaging_episode_started_at,
                messaging_episode_auth_version
            ) VALUES
                (30, NULL, 503, 30, 'EXTERNAL', 'ACTIVE',
                 1, 1, CURRENT_TIMESTAMP(6), 1),
                (31, NULL, 503, 31, 'INTERNAL', 'DISABLED',
                 1, 1, CURRENT_TIMESTAMP(6), 1),
                (32, NULL, 504, 32, 'INTERNAL', 'ACTIVE',
                 1, 1, CURRENT_TIMESTAMP(6), 1)
            """);
        clearInvocations(jdbc);

        assertThat(repository.assignMissingActiveInternalMemberPublicIds(PROJECT_ID))
            .isZero();
        assertThat(updateCallCount()).isEqualTo(1L);
        assertThat(sqlCallCount()).isZero();
        assertThat(jdbc.queryForList("""
            SELECT public_id
            FROM collab_project_members
            WHERE id IN (30, 31, 32)
            ORDER BY id
            """, new MapSqlParameterSource(), String.class))
            .containsExactly(null, null, null);
    }

    @Test
    void concurrentProjectReconciliationAssignsEveryMemberExactlyOnce() throws Exception {
        insertMember(22L, 8L, null, "李工", 1L, EPISODE_STARTED_AT);
        insertMember(23L, 9L, null, "王工", 1L, EPISODE_STARTED_AT);
        clearInvocations(jdbc);
        var ready = new CountDownLatch(2);
        var release = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var task = (java.util.concurrent.Callable<Integer>) () -> {
                ready.countDown();
                release.await();
                return repository.assignMissingActiveInternalMemberPublicIds(PROJECT_ID);
            };
            var first = executor.submit(task);
            var second = executor.submit(task);
            ready.await();
            release.countDown();

            assertThat(first.get() + second.get()).isEqualTo(2);
        }

        assertThat(updateCallCount()).isEqualTo(2L);
        assertThat(sqlCallCount()).isZero();
        assertThat(jdbc.queryForList("""
            SELECT public_id
            FROM collab_project_members
            WHERE project_id = :projectId AND id IN (22, 23)
            ORDER BY id
            """, new MapSqlParameterSource("projectId", PROJECT_ID), String.class))
            .hasSize(2)
            .allSatisfy(publicId -> assertThat(publicId)
                .matches("mbr_[0-9a-f]{32}"))
            .doesNotHaveDuplicates();
    }

    @Test
    void databaseReservationTimestampDrivesConversationMessageAndMention() {
        insertMember(
            22L,
            8L,
            "mbr_ffffffffffffffffffffffffffffffff",
            "李工",
            1L,
            EPISODE_STARTED_AT
        );
        insertConversation(31L, conversationPublicId(31), 0L);
        Conversation conversation = conversation(31L, 0L);

        var reservation = repository.reserveNextSequence(PROJECT_ID, conversation.id());
        var created = repository.insertMessage(
            PROJECT_ID,
            conversation,
            actor(),
            messagePublicId(1),
            "device:clock",
            "a".repeat(64),
            "数据库时间",
            reservation,
            List.of(member(22L, 8L, "mbr_ffffffffffffffffffffffffffffffff", "李工", 1L))
        );

        var times = jdbc.queryForMap("""
            SELECT conversation.last_message_at,
                   message.created_at AS message_created_at,
                   mention.created_at AS mention_created_at
            FROM collab_conversations conversation
            JOIN collab_messages message ON message.conversation_id = conversation.id
            JOIN collab_message_mentions mention ON mention.message_id = message.id
            WHERE conversation.id = 31
            """, new MapSqlParameterSource());
        assertThat(created.createdAt()).isEqualTo(reservation.createdAt());
        assertThat(((Timestamp) times.get("LAST_MESSAGE_AT")).toInstant())
            .isEqualTo(reservation.createdAt());
        assertThat(((Timestamp) times.get("MESSAGE_CREATED_AT")).toInstant())
            .isEqualTo(reservation.createdAt());
        assertThat(((Timestamp) times.get("MENTION_CREATED_AT")).toInstant())
            .isEqualTo(reservation.createdAt());
        assertThat(created.createdAt()).isAfter(actor().episodeStartedAt());
    }

    @Test
    void writeLocksUseOneDeterministicCoreUserThenMemberOrder() {
        insertMember(
            22L,
            8L,
            "mbr_ffffffffffffffffffffffffffffffff",
            "李工",
            1L,
            EPISODE_STARTED_AT
        );

        assertThat(repository.lockCoreUsersInOrder(List.of(8L, 7L, 8L)))
            .containsExactly(7L, 8L);
        assertThat(repository.lockInternalMembersInOrder(
            PROJECT_ID,
            List.of(22L, ACTOR_ID, 22L)
        )).extracting(MessagingRepository.LockedMember::memberId)
            .containsExactly(ACTOR_ID, 22L);
        assertThat(repository.lockInternalMembersInOrder(PROJECT_ID, List.of(999L)))
            .isEmpty();
    }

    @Test
    void microsecondReservationRemainsVisibleToAMemberRejoiningInTheSameSecond() {
        insertConversation(31L, conversationPublicId(31), 0L);
        Conversation conversation = conversation(31L, 0L);
        var reservation = repository.reserveNextSequence(PROJECT_ID, conversation.id());
        Instant rejoinedAt = reservation.createdAt().minusNanos(1_000);
        jdbc.update("""
            UPDATE collab_project_members
            SET messaging_episode = 3,
                messaging_episode_started_at = :rejoinedAt
            WHERE project_id = :projectId AND id = :memberId
            """, new MapSqlParameterSource()
            .addValue("projectId", PROJECT_ID)
            .addValue("memberId", ACTOR_ID)
            .addValue("rejoinedAt", rejoinedAt));
        Member rejoined = new Member(
            ACTOR_ID,
            actorPublicId(),
            7L,
            "张工",
            3L,
            rejoinedAt
        );
        repository.insertMessage(
            PROJECT_ID,
            conversation,
            rejoined,
            messagePublicId(2),
            "device:same-second",
            "b".repeat(64),
            "同秒重新加入",
            reservation,
            List.of()
        );

        assertThat(repository.listMessages(
            PROJECT_ID,
            conversation,
            rejoined,
            MessageDirection.LATEST,
            null,
            10
        )).extracting(MessagingRepository.StoredMessage::publicId)
            .containsExactly(messagePublicId(2));
    }

    @Test
    void messageExistenceQueriesKeepCursorAndVisibilitySqlTokensSeparated() {
        insertConversation(31L, conversationPublicId(31), 3L);
        insertRawMessage(71L, 31L, 1L);
        insertRawMessage(72L, 31L, 2L);
        insertRawMessage(73L, 31L, 3L);

        assertThat(repository.hasMessageBefore(
            PROJECT_ID,
            conversation(31L, 3L),
            actor(),
            2L
        )).isTrue();
        assertThat(repository.hasMessageAfter(
            PROJECT_ID,
            conversation(31L, 3L),
            actor(),
            2L
        )).isTrue();
    }

    @Test
    void rateWindowUsesDatabaseClockInsteadOfAnApplicationSuppliedInstant() {
        insertConversation(31L, conversationPublicId(31), 0L);
        jdbc.update("""
            INSERT INTO collab_messages (
                public_id, project_id, conversation_id, sender_member_id,
                sender_episode, client_message_key, request_digest, message_type,
                body_text, sequence, created_at
            ) VALUES
                (:recentId, :projectId, 31, :memberId, 2, 'recent', :digest,
                 'TEXT', '最近', 1, CURRENT_TIMESTAMP(6)),
                (:olderId, :projectId, 31, :memberId, 1, 'older', :digest,
                 'TEXT', '稍早', 2, TIMESTAMPADD(SECOND, -20, CURRENT_TIMESTAMP(6)))
            """, new MapSqlParameterSource()
            .addValue("recentId", messagePublicId(3))
            .addValue("olderId", messagePublicId(4))
            .addValue("projectId", PROJECT_ID)
            .addValue("memberId", ACTOR_ID)
            .addValue("digest", "c".repeat(64)));

        assertThat(repository.countMessagesInWindow(PROJECT_ID, actor(), 10)).isEqualTo(1);
        assertThat(repository.countMessagesInWindow(PROJECT_ID, actor(), 60)).isEqualTo(2);
    }

    @Test
    void activeMemberAuthorizationDriftStartsANewMessagingEpisodeWithoutATrigger() {
        jdbc.getJdbcTemplate().update("""
            UPDATE collab_project_members
            SET auth_version = 5,
                messaging_episode_auth_version = 3
            WHERE project_id = 503 AND id = 21
            """);

        Member reconciled = repository.ensureActiveInternalMember(PROJECT_ID, ACTOR_ID);

        assertThat(reconciled.messagingEpisode()).isEqualTo(3L);
        assertThat(jdbc.queryForMap("""
            SELECT auth_version, messaging_episode,
                   messaging_episode_auth_version,
                   messaging_episode_started_at
            FROM collab_project_members
            WHERE project_id = 503 AND id = 21
            """, new MapSqlParameterSource()))
            .containsEntry("AUTH_VERSION", 5L)
            .containsEntry("MESSAGING_EPISODE", 3L)
            .containsEntry("MESSAGING_EPISODE_AUTH_VERSION", 5L);
    }

    @Test
    void actorDirectContextSurvivesCounterpartRevocationButRejectsUnknownAndDiscussion() {
        insertMember(
            22L,
            8L,
            "mbr_ffffffffffffffffffffffffffffffff",
            "李工",
            1L,
            EPISODE_STARTED_AT
        );
        String directId = conversationPublicId(41L);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_conversations (
                id, public_id, project_id, conversation_type,
                direct_member_low_id, direct_member_high_id,
                status, last_sequence, created_by_member_id, created_at
            ) VALUES (
                41, ?, 503, 'DIRECT', 21, 22,
                'ACTIVE', 0, 21, CURRENT_TIMESTAMP(6)
            )
            """, directId);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_conversation_participants (
                project_id, conversation_id, member_id, member_episode,
                joined_sequence, status, joined_at
            ) VALUES
                (503, 41, 21, 2, 0, 'ACTIVE', CURRENT_TIMESTAMP(6)),
                (503, 41, 22, 1, 0, 'ACTIVE', CURRENT_TIMESTAMP(6))
            """);

        assertThat(repository.findVisibleConversation(PROJECT_ID, directId, actor()))
            .isPresent();
        assertThat(repository.isCurrentActorDirectConversation(
            PROJECT_ID,
            directId,
            actor()
        )).isTrue();

        jdbc.getJdbcTemplate().update("""
            UPDATE collab_project_members
            SET messaging_episode = 2,
                messaging_episode_auth_version = auth_version + 1,
                auth_version = auth_version + 1
            WHERE project_id = 503 AND id = 22
            """);

        assertThat(repository.findVisibleConversation(PROJECT_ID, directId, actor()))
            .isEmpty();
        assertThat(repository.isCurrentActorDirectConversation(
            PROJECT_ID,
            directId,
            actor()
        )).isTrue();
        assertThat(repository.isCurrentActorDirectConversation(
            PROJECT_ID,
            conversationPublicId(999L),
            actor()
        )).isFalse();

        insertConversation(31L, conversationPublicId(31L), 0L);
        assertThat(repository.isCurrentActorDirectConversation(
            PROJECT_ID,
            conversationPublicId(31L),
            actor()
        )).isFalse();
    }

    @Test
    void lockedMemberReadNeverMutatesLegacyAuthorizationState() {
        jdbc.getJdbcTemplate().update("""
            UPDATE collab_project_members
            SET auth_version = 5,
                messaging_episode_auth_version = 3
            WHERE project_id = 503 AND id = 21
            """);

        assertThat(repository.findLockedActiveInternalMember(PROJECT_ID, ACTOR_ID))
            .isEmpty();
        assertThat(jdbc.queryForMap("""
            SELECT auth_version, messaging_episode,
                   messaging_episode_auth_version
            FROM collab_project_members
            WHERE project_id = 503 AND id = 21
            """, new MapSqlParameterSource()))
            .containsEntry("AUTH_VERSION", 5L)
            .containsEntry("MESSAGING_EPISODE", 2L)
            .containsEntry("MESSAGING_EPISODE_AUTH_VERSION", 3L);
    }

    @Test
    void publicIdPreflightSnapshotNeverReconcilesOrUpdatesAuthorizationDrift() {
        jdbc.getJdbcTemplate().update("""
            UPDATE collab_project_members
            SET auth_version = 5,
                messaging_episode_auth_version = 3
            WHERE project_id = 503 AND id = 21
            """);
        clearInvocations(jdbc);

        assertThat(repository.findActiveInternalMemberSnapshot(PROJECT_ID, actorPublicId()))
            .get()
            .extracting(Member::messagingEpisode)
            .isEqualTo(2L);
        assertThat(updateCallCount()).isZero();
        assertThat(jdbc.queryForMap("""
            SELECT auth_version, messaging_episode,
                   messaging_episode_auth_version
            FROM collab_project_members
            WHERE project_id = 503 AND id = 21
            """, new MapSqlParameterSource()))
            .containsEntry("AUTH_VERSION", 5L)
            .containsEntry("MESSAGING_EPISODE", 2L)
            .containsEntry("MESSAGING_EPISODE_AUTH_VERSION", 3L);
    }

    @Test
    void memberIdPreflightSnapshotNeverReconcilesOrUpdatesAuthorizationDrift() {
        jdbc.getJdbcTemplate().update("""
            UPDATE collab_project_members
            SET auth_version = 5,
                messaging_episode_auth_version = 3
            WHERE project_id = 503 AND id = 21
            """);
        clearInvocations(jdbc);

        assertThat(repository.findActiveInternalMemberSnapshot(PROJECT_ID, ACTOR_ID))
            .get()
            .extracting(Member::messagingEpisode)
            .isEqualTo(2L);
        assertThat(updateCallCount()).isZero();
        assertThat(jdbc.queryForMap("""
            SELECT auth_version, messaging_episode,
                   messaging_episode_auth_version
            FROM collab_project_members
            WHERE project_id = 503 AND id = 21
            """, new MapSqlParameterSource()))
            .containsEntry("AUTH_VERSION", 5L)
            .containsEntry("MESSAGING_EPISODE", 2L)
            .containsEntry("MESSAGING_EPISODE_AUTH_VERSION", 3L);
    }

    @Test
    void archivedMemberReadAlsoReconcilesLegacyAuthorizationDrift() {
        jdbc.getJdbcTemplate().update("""
            UPDATE collab_project_members
            SET auth_version = 5,
                messaging_episode_auth_version = 3
            WHERE project_id = 503 AND id = 21
            """);
        jdbc.getJdbcTemplate().update("""
            UPDATE core_projects
            SET deleted = 1, status = 'INACTIVE', asset_status = 'ARCHIVED'
            WHERE id = 503
            """);

        assertThat(repository.findArchivedInternalMember(PROJECT_ID, ACTOR_ID))
            .get()
            .extracting(Member::messagingEpisode)
            .isEqualTo(3L);
    }

    @Test
    void archivedReadQueriesAcceptOnlyTheExactArchivedProjectState() {
        insertConversation(31L, conversationPublicId(31), 1L);
        insertRawMessage(71L, 31L, 1L);
        jdbc.getJdbcTemplate().update("""
            UPDATE core_projects
            SET deleted = 1,
                status = 'INACTIVE',
                asset_status = 'ARCHIVED'
            WHERE id = 503
            """);

        Member archivedActor = repository.findArchivedInternalMember(PROJECT_ID, ACTOR_ID)
            .orElseThrow();
        Conversation archivedConversation = repository.findArchivedProjectDiscussion(PROJECT_ID)
            .orElseThrow();

        assertThat(repository.listVisibleArchivedConversations(
            PROJECT_ID,
            archivedActor,
            false,
            0,
            0,
            50
        )).extracting(view -> view.conversation().publicId())
            .containsExactly(conversationPublicId(31));
        assertThat(repository.findVisibleArchivedConversation(
            PROJECT_ID,
            conversationPublicId(31),
            archivedActor
        )).contains(archivedConversation);
        assertThat(repository.listMessages(
            PROJECT_ID,
            archivedConversation,
            archivedActor,
            MessageDirection.LATEST,
            null,
            50
        )).extracting(MessagingRepository.StoredMessage::publicId)
            .containsExactly(messagePublicId(71));
        assertThat(repository.maxVisibleArchivedMessageId(PROJECT_ID, archivedActor))
            .isEqualTo(71L);

        assertThat(repository.findActiveInternalMember(PROJECT_ID, ACTOR_ID)).isEmpty();
        assertThat(repository.findProjectDiscussion(PROJECT_ID)).isEmpty();
        assertThat(repository.listVisibleConversations(
            PROJECT_ID,
            archivedActor,
            false,
            0,
            0,
            50
        )).isEmpty();
    }

    @Test
    void mentionCandidateSearchAndLimitAreAppliedByTheDatabase() {
        insertMember(
            22L,
            8L,
            "mbr_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "alice",
            1L,
            EPISODE_STARTED_AT
        );
        insertMember(
            23L,
            9L,
            "mbr_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            "albert",
            1L,
            EPISODE_STARTED_AT
        );
        insertMember(
            24L,
            10L,
            "mbr_cccccccccccccccccccccccccccccccc",
            "李工",
            1L,
            EPISODE_STARTED_AT
        );

        var candidates = repository.listActiveInternalMembers(
            PROJECT_ID,
            ACTOR_ID,
            "al",
            1
        );

        assertThat(candidates).hasSize(1);
        assertThat(candidates.getFirst().displayName()).isEqualTo("albert");
    }

    @Test
    void unreadSummaryCountsAllVisibleMessagesAndMentionsInOneAggregateQuery() {
        insertMember(
            22L,
            8L,
            "mbr_ffffffffffffffffffffffffffffffff",
            "李工",
            1L,
            EPISODE_STARTED_AT
        );
        insertConversation(31L, conversationPublicId(31), 2L);
        insertRawMessageFrom(71L, 31L, 1L, 22L, 1L);
        insertRawMessageFrom(72L, 31L, 2L, 22L, 1L);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_message_mentions (
                project_id, message_id, conversation_id, mentioned_member_id, created_at
            ) VALUES (503, 72, 31, 21, CURRENT_TIMESTAMP(6))
            """);
        clearInvocations(jdbc);

        var summary = repository.countUnreadSummary(PROJECT_ID, actor());

        assertThat(summary.unreadCount()).isEqualTo(2);
        assertThat(summary.mentionCount()).isEqualTo(1);
        assertThat(sqlCallCount()).isEqualTo(1L);
    }

    @Test
    void lockedDirectConversationQueriesOnlyLockTheConversationLedgerTable() {
        Member target = member(
            22L,
            8L,
            "mbr_ffffffffffffffffffffffffffffffff",
            "李工",
            1L
        );
        insertMember(
            target.id(),
            target.userId(),
            target.publicId(),
            target.displayName(),
            target.messagingEpisode(),
            EPISODE_STARTED_AT
        );
        MessagingPublicIdGenerator publicIds = mock(MessagingPublicIdGenerator.class);
        when(publicIds.conversationId())
            .thenReturn("cnv_0123456789abcdef0123456789abcdef");
        repository = new JdbcMessagingRepository(jdbc, publicIds);
        clearInvocations(jdbc);

        assertThatThrownBy(() -> repository.openDirect(PROJECT_ID, actor(), target))
            .isInstanceOf(org.springframework.jdbc.BadSqlGrammarException.class);
        assertConversationOnlyForUpdateSql();

        clearInvocations(jdbc);
        assertThat(repository.findLockedDirectConversation(
            PROJECT_ID,
            "cnv_0123456789abcdef0123456789abcdef",
            ACTOR_ID,
            target.id()
        )).isPresent();
        assertConversationOnlyForUpdateSql();
    }

    @Test
    void mentionsIncludeVisibleDirectConversationMessages() {
        insertMember(
            22L,
            8L,
            "mbr_ffffffffffffffffffffffffffffffff",
            "李工",
            1L,
            EPISODE_STARTED_AT
        );
        insertDirectConversation(31L, conversationPublicId(31), ACTOR_ID, 22L, 1L);
        insertRawMessageFrom(72L, 31L, 1L, 22L, 1L);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_message_mentions (
                project_id, message_id, conversation_id, mentioned_member_id, created_at
            ) VALUES (503, 72, 31, 21, CURRENT_TIMESTAMP(6))
            """);

        var mentions = repository.listMentions(
            PROJECT_ID,
            actor(),
            MessageDirection.LATEST,
            null,
            10
        );

        assertThat(mentions)
            .extracting(mentioned -> mentioned.message().publicId())
            .containsExactly(messagePublicId(72));
    }

    @Test
    void rejoinedMemberCanReuseOldEpisodeIdempotencyKeyWithoutReceivingOldBody() {
        insertConversation(31L, conversationPublicId(31), 1L);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_messages (
                id, public_id, project_id, conversation_id, sender_member_id,
                sender_episode, client_message_key, request_digest,
                message_type, body_text, sequence, created_at
            ) VALUES (
                71, 'msg_11111111111111111111111111111111', 503, 31, 21,
                1, 'device:reused', REPEAT('a', 64),
                'TEXT', '旧会话正文', 1, CURRENT_TIMESTAMP(6)
            )
            """);

        assertThat(repository.findIdempotentMessage(
            PROJECT_ID,
            31L,
            actor(),
            "device:reused"
        )).isEmpty();

        var reservation = repository.reserveNextSequence(PROJECT_ID, 31L);
        var created = repository.insertMessage(
            PROJECT_ID,
            conversation(31L, 1L),
            actor(),
            messagePublicId(2),
            "device:reused",
            "b".repeat(64),
            "新会话正文",
            reservation,
            List.of()
        );

        assertThat(created.body()).isEqualTo("新会话正文");
        assertThat(jdbc.getJdbcTemplate().queryForObject(
            "SELECT COUNT(*) FROM collab_messages WHERE client_message_key = 'device:reused'",
            Integer.class
        )).isEqualTo(2);
    }

    @Test
    void explicitIncrementalModeWithZeroCursorDoesNotBecomeHistoricalListing() {
        insertConversation(31L, conversationPublicId(31), 0L);
        insertConversation(32L, conversationPublicId(32), 1L);
        insertRawMessage(72L, 32L, 1L);

        var historical = repository.listVisibleConversations(
            PROJECT_ID, actor(), false, 0L, 0L, 50
        );
        var incremental = repository.listVisibleConversations(
            PROJECT_ID, actor(), true, 0L, 0L, 50
        );

        assertThat(historical).extracting(view -> view.conversation().id())
            .containsExactly(32L, 31L);
        assertThat(incremental).extracting(view -> view.conversation().id())
            .containsExactly(32L);
    }

    @Test
    void fiftyConversationSummariesUseConstantNumberOfSqlCalls() {
        for (long index = 1; index <= 50; index++) {
            long conversationId = 100L + index;
            insertConversation(conversationId, conversationPublicId(conversationId), 1L);
            insertRawMessage(1000L + index, conversationId, 1L);
        }
        clearInvocations(jdbc);

        var conversations = repository.listVisibleConversations(
            PROJECT_ID, actor(), false, 0L, 0L, 50
        );

        assertThat(conversations).hasSize(50);
        assertThat(sqlCallCount()).isLessThanOrEqualTo(6L);
    }

    @Test
    void fiftyMessagesAndTheirMentionsUseTwoSqlQueries() {
        insertMember(
            22L,
            8L,
            "mbr_ffffffffffffffffffffffffffffffff",
            "李工",
            1L,
            EPISODE_STARTED_AT
        );
        insertConversation(31L, conversationPublicId(31), 50L);
        for (long index = 1; index <= 50; index++) {
            long messageId = 2000L + index;
            insertRawMessage(messageId, 31L, index);
            jdbc.getJdbcTemplate().update("""
                INSERT INTO collab_message_mentions (
                    project_id, message_id, conversation_id, mentioned_member_id, created_at
                ) VALUES (503, ?, 31, 22, CURRENT_TIMESTAMP(6))
                """, messageId);
        }
        clearInvocations(jdbc);

        var messages = repository.listMessages(
            PROJECT_ID,
            conversation(31L, 50L),
            actor(),
            MessageDirection.LATEST,
            null,
            50
        );

        assertThat(messages).hasSize(50);
        assertThat(messages).allSatisfy(message ->
            assertThat(message.mentionedMemberPublicIds())
                .containsExactly("mbr_ffffffffffffffffffffffffffffffff")
        );
        assertThat(sqlCallCount()).isEqualTo(2L);
    }

    private long sqlCallCount() {
        return mockingDetails(jdbc).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().startsWith("query"))
            .count();
    }

    private long updateCallCount() {
        return mockingDetails(jdbc).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().equals("update"))
            .count();
    }

    private void assertConversationOnlyForUpdateSql() {
        List<String> lockingQueries = mockingDetails(jdbc).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().startsWith("query"))
            .map(invocation -> invocation.getArgument(0).toString())
            .filter(sql -> sql.contains("FOR UPDATE"))
            .filter(sql -> sql.contains("FROM collab_conversations conversation"))
            .toList();
        assertThat(lockingQueries).hasSize(1);
        assertThat(lockingQueries.getFirst())
            .contains("FROM collab_conversations conversation")
            .doesNotContain("core_projects")
            .doesNotContain("core_users")
            .doesNotContain("collab_project_spaces")
            .doesNotContain("JOIN");
    }

    private void insertMember(
        long memberId,
        long userId,
        String publicId,
        String displayName,
        long episode,
        Instant episodeStartedAt
    ) {
        jdbc.getJdbcTemplate().update(
            "INSERT INTO core_users (id, display_name, status) VALUES (?, ?, 'ACTIVE')",
            userId,
            displayName
        );
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_project_members (
                id, public_id, project_id, user_id, member_type, status,
                auth_version, messaging_episode, messaging_episode_started_at,
                messaging_episode_auth_version
            ) VALUES (?, ?, 503, ?, 'INTERNAL', 'ACTIVE', 3, ?, ?, 3)
            """, memberId, publicId, userId, episode, Timestamp.from(episodeStartedAt));
    }

    private void insertConversation(long id, String publicId, long lastSequence) {
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_conversations (
                id, public_id, project_id, conversation_type, discussion_marker,
                status, last_sequence, last_message_at, created_by_member_id, created_at
            ) VALUES (?, ?, 503, 'PROJECT_DISCUSSION', 1,
                      'ACTIVE', ?, CURRENT_TIMESTAMP(6), 21, CURRENT_TIMESTAMP(6))
            """, id, publicId, lastSequence);
    }

    private void insertDirectConversation(
        long id,
        String publicId,
        long firstMemberId,
        long secondMemberId,
        long lastSequence
    ) {
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_conversations (
                id, public_id, project_id, conversation_type,
                direct_member_low_id, direct_member_high_id,
                status, last_sequence, last_message_at, created_by_member_id, created_at
            ) VALUES (?, ?, 503, 'DIRECT', ?, ?,
                      'ACTIVE', ?, CURRENT_TIMESTAMP(6), ?, CURRENT_TIMESTAMP(6))
            """, id, publicId, firstMemberId, secondMemberId, lastSequence, firstMemberId);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_conversation_participants (
                project_id, conversation_id, member_id, member_episode,
                joined_sequence, status, joined_at
            ) VALUES
                (503, ?, ?, 2, 0, 'ACTIVE', CURRENT_TIMESTAMP(6)),
                (503, ?, ?, 1, 0, 'ACTIVE', CURRENT_TIMESTAMP(6))
            """, id, firstMemberId, id, secondMemberId);
    }

    private void insertRawMessage(long id, long conversationId, long sequence) {
        insertRawMessageFrom(id, conversationId, sequence, ACTOR_ID, 2L);
    }

    private void insertRawMessageFrom(
        long id,
        long conversationId,
        long sequence,
        long senderMemberId,
        long senderEpisode
    ) {
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_messages (
                id, public_id, project_id, conversation_id, sender_member_id,
                sender_episode, client_message_key, request_digest,
                message_type, body_text, sequence, created_at
            ) VALUES (?, ?, 503, ?, ?, ?, ?, REPEAT('a', 64),
                      'TEXT', ?, ?, CURRENT_TIMESTAMP(6))
            """,
            id,
            messagePublicId(id),
            conversationId,
            senderMemberId,
            senderEpisode,
            "device:" + id,
            "message-" + id,
            sequence
        );
    }

    private static Member actor() {
        return member(ACTOR_ID, 7L, actorPublicId(), "张工", 2L);
    }

    private static Member member(
        long id,
        long userId,
        String publicId,
        String name,
        long episode
    ) {
        return new Member(id, publicId, userId, name, episode, EPISODE_STARTED_AT);
    }

    private static Conversation conversation(long id, long lastSequence) {
        return new Conversation(
            id,
            conversationPublicId(id),
            Conversation.Type.PROJECT_DISCUSSION,
            lastSequence,
            null,
            null
        );
    }

    private static String actorPublicId() {
        return "mbr_0123456789abcdef0123456789abcdef";
    }

    private static String conversationPublicId(long id) {
        return "cnv_" + String.format("%032x", id);
    }

    private static String messagePublicId(long id) {
        return "msg_" + String.format("%032x", id);
    }

    private static void createSchema(NamedParameterJdbcTemplate jdbc) {
        var sql = jdbc.getJdbcTemplate();
        sql.execute("""
            CREATE ALIAS RANDOM_BYTES
            FOR 'com.zhuoyu.delivery.collaboration.messaging.JdbcMessagingRepositoryTest.randomBytes'
            """);
        sql.execute("""
            CREATE ALIAS HEX
            FOR 'com.zhuoyu.delivery.collaboration.messaging.JdbcMessagingRepositoryTest.hex'
            """);
        sql.execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                deleted INT,
                status VARCHAR(16),
                asset_status VARCHAR(16)
            )
            """);
        sql.execute("""
            CREATE TABLE core_users (
                id BIGINT PRIMARY KEY, display_name VARCHAR(255), status VARCHAR(16)
            )
            """);
        sql.execute("CREATE TABLE collab_project_spaces (project_id BIGINT PRIMARY KEY, status VARCHAR(16))");
        sql.execute("""
            CREATE TABLE collab_project_members (
                id BIGINT PRIMARY KEY,
                public_id VARCHAR(48) UNIQUE,
                project_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                member_type VARCHAR(16) NOT NULL,
                status VARCHAR(16) NOT NULL,
                auth_version BIGINT NOT NULL,
                messaging_episode BIGINT NOT NULL,
                messaging_episode_started_at TIMESTAMP(6) NOT NULL,
                messaging_episode_auth_version BIGINT NOT NULL
            )
            """);
        sql.execute("""
            CREATE TABLE collab_conversations (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                public_id VARCHAR(48) NOT NULL,
                project_id BIGINT NOT NULL,
                conversation_type VARCHAR(32) NOT NULL,
                discussion_marker INT,
                direct_member_low_id BIGINT,
                direct_member_high_id BIGINT,
                status VARCHAR(16) NOT NULL,
                last_sequence BIGINT NOT NULL DEFAULT 0,
                last_message_at TIMESTAMP(6),
                created_by_member_id BIGINT NOT NULL,
                created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
            )
            """);
        sql.execute("""
            CREATE TABLE collab_conversation_participants (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                conversation_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                member_episode BIGINT NOT NULL,
                joined_sequence BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL,
                joined_at TIMESTAMP(6) NOT NULL,
                left_at TIMESTAMP(6),
                UNIQUE (project_id, conversation_id, member_id)
            )
            """);
        sql.execute("""
            CREATE TABLE collab_messages (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                public_id VARCHAR(48) NOT NULL UNIQUE,
                project_id BIGINT NOT NULL,
                conversation_id BIGINT NOT NULL,
                sender_member_id BIGINT NOT NULL,
                sender_episode BIGINT NOT NULL,
                client_message_key VARCHAR(128) NOT NULL,
                request_digest CHAR(64) NOT NULL,
                message_type VARCHAR(32) NOT NULL,
                body_text VARCHAR(4000) NOT NULL,
                sequence BIGINT NOT NULL,
                created_at TIMESTAMP(6) NOT NULL,
                UNIQUE (conversation_id, sequence),
                UNIQUE (conversation_id, sender_member_id, sender_episode, client_message_key)
            )
            """);
        sql.execute("""
            CREATE TABLE collab_message_mentions (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                message_id BIGINT NOT NULL,
                conversation_id BIGINT NOT NULL,
                mentioned_member_id BIGINT NOT NULL,
                created_at TIMESTAMP(6) NOT NULL,
                UNIQUE (project_id, message_id, mentioned_member_id)
            )
            """);
        sql.execute("""
            CREATE TABLE collab_conversation_read_positions (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                conversation_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                member_episode BIGINT NOT NULL,
                last_read_sequence BIGINT NOT NULL,
                read_at TIMESTAMP(6) NOT NULL,
                UNIQUE (project_id, conversation_id, member_id)
            )
            """);
    }

    public static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    public static String hex(byte[] bytes) {
        return java.util.HexFormat.of().formatHex(bytes);
    }
}
