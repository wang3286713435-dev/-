package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedParticipant;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.SequenceReservation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CollaborationMessageWriteServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String CONVERSATION_ID = "cnv_0123456789abcdef0123456789abcdef";
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");

    @Test
    void rateLimitUsesTheDatabaseWindowForBothAheadAndBehindJvmClocks() {
        for (long skewSeconds : List.of(-86_400L, 86_400L)) {
            MessagingRepository repository = mock(MessagingRepository.class);
            ProjectAuthorizationApplicationService authorization =
                mock(ProjectAuthorizationApplicationService.class);
            CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
            properties.setMessagesPerTenSeconds(10);
            Member sender = actor();
            Conversation conversation = discussion();
            when(repository.findLockedActiveInternalMember(PROJECT_ID, sender.id()))
                .thenReturn(Optional.of(sender));
            stubLocks(repository, context().memberAuthVersion(), sender);
            when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, sender))
                .thenReturn(Optional.of(conversation));
            when(repository.findIdempotentMessage(
                PROJECT_ID,
                conversation.id(),
                sender,
                "device:clock-skew"
            )).thenReturn(Optional.empty());
            when(repository.countMessagesInWindow(PROJECT_ID, sender, 10)).thenReturn(10);
            var service = newService(
                properties,
                repository,
                mock(MessagingPublicIdGenerator.class),
                Clock.fixed(NOW.plusSeconds(skewSeconds), ZoneOffset.UTC),
                mock(ProjectAuditService.class),
                authorization
            );

            assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
                PROJECT_ID,
                context(),
                sender,
                CONVERSATION_ID,
                "device:clock-skew",
                "a".repeat(64),
                "数据库时钟限流",
                List.of()
            ))).isInstanceOfSatisfying(MessagingRateLimitException.class, exception ->
                org.assertj.core.api.Assertions.assertThat(exception.getRetryAfterSeconds())
                    .isEqualTo(10)
            );

            verify(repository).countMessagesInWindow(PROJECT_ID, sender, 10);
        }
    }

    @Test
    void sendLocksThenRevalidatesAuthVersionAndCentralCapability() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
        Member sender = actor();
        Conversation conversation = discussion();
        stubLocks(repository, context().memberAuthVersion(), sender);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, sender.id()))
            .thenReturn(Optional.of(sender));
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, sender))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            conversation.id(),
            sender,
            "device:authorized"
        )).thenReturn(Optional.empty());
        when(repository.countMessagesInWindow(PROJECT_ID, sender, 10)).thenReturn(10);
        var service = newService(
            properties,
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization
        );

        assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender,
            CONVERSATION_ID,
            "device:authorized",
            "a".repeat(64),
            "权限复核",
            List.of()
        ))).isInstanceOf(MessagingRateLimitException.class);

        var ordered = inOrder(repository, authorization);
        ordered.verify(authorization).listAllowedUserIds(
            PROJECT_ID,
            List.of(context().userId()),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );
        ordered.verify(authorization).listAllowedUserIds(
            PROJECT_ID,
            List.of(context().userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        );
        ordered.verify(repository).lockInternalMembersInOrder(
            PROJECT_ID,
            List.of(sender.id())
        );
        ordered.verify(repository).findLockedActiveInternalMember(PROJECT_ID, sender.id());
        ordered.verify(repository).findVisibleConversation(PROJECT_ID, CONVERSATION_ID, sender);
    }

    @Test
    void staleMemberAuthVersionIsAStableUnauthorizedResponseBeforeAnyWrite() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        Member sender = actor();
        stubLocks(repository, context().memberAuthVersion() + 1, sender);
        var service = newService(
            new CollaborationMessagingProperties(),
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization
        );

        assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender,
            CONVERSATION_ID,
            "device:stale",
            "a".repeat(64),
            "过期会话",
            List.of()
        ))).isInstanceOfSatisfying(BusinessException.class, exception -> {
            org.assertj.core.api.Assertions.assertThat(exception.getCode())
                .isEqualTo("COLLABORATION_SESSION_INVALID");
            org.assertj.core.api.Assertions.assertThat(exception.getStatus().value())
                .isEqualTo(401);
        });

        verify(repository, never()).findLockedActiveInternalMember(PROJECT_ID, sender.id());
    }

    @Test
    void missingMemberRowIsAStableNotFoundResponseInsteadOfRepositoryException() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        Member sender = actor();
        when(repository.lockCoreUsersInOrder(List.of(sender.userId())))
            .thenReturn(List.of(sender.userId()));
        when(repository.lockInternalMembersInOrder(PROJECT_ID, List.of(sender.id())))
            .thenReturn(List.of());
        var service = newService(
            new CollaborationMessagingProperties(),
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization
        );

        assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender,
            CONVERSATION_ID,
            "device:removed",
            "a".repeat(64),
            "成员已移除",
            List.of()
        ))).isInstanceOfSatisfying(BusinessException.class, exception -> {
            org.assertj.core.api.Assertions.assertThat(exception.getCode())
                .isEqualTo("COLLAB_CONVERSATION_NOT_FOUND");
            org.assertj.core.api.Assertions.assertThat(exception.getStatus().value())
                .isEqualTo(404);
        });
    }

    @Test
    void capabilityRevokedAfterPreflightIsRejectedInsideTheWriteTransaction() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        Member sender = actor();
        stubLocks(repository, context().memberAuthVersion(), sender);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, sender.id()))
            .thenReturn(Optional.of(sender));
        var service = newService(
            new CollaborationMessagingProperties(),
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization
        );
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(context().userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of());

        assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender,
            CONVERSATION_ID,
            "device:revoked",
            "a".repeat(64),
            "权限已撤销",
            List.of()
        ))).isInstanceOfSatisfying(BusinessException.class, exception -> {
            org.assertj.core.api.Assertions.assertThat(exception.getCode())
                .isEqualTo("COLLAB_ACTION_FORBIDDEN");
            org.assertj.core.api.Assertions.assertThat(exception.getStatus().value())
                .isEqualTo(403);
        });

        verify(repository, never()).findVisibleConversation(
            PROJECT_ID,
            CONVERSATION_ID,
            sender
        );
    }

    @Test
    void mentionRevokedAfterOrdinarySendPreflightIsRejectedInsideTheWriteTransaction() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        Member sender = actor();
        Member mention = new Member(
            22L,
            "mbr_ffffffffffffffffffffffffffffffff",
            8L,
            "李工",
            1,
            NOW.minusSeconds(60)
        );
        Conversation conversation = discussion();
        stubLocks(repository, context().memberAuthVersion(), sender, mention);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, sender.id()))
            .thenReturn(Optional.of(sender));
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, sender))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            conversation.id(),
            sender,
            "device:mention-revoked"
        )).thenReturn(Optional.empty());
        when(repository.findLockedActiveInternalMember(PROJECT_ID, mention.id()))
            .thenReturn(Optional.of(mention));
        SequenceReservation reservation = new SequenceReservation(8, NOW);
        when(repository.reserveNextSequence(PROJECT_ID, conversation.id()))
            .thenReturn(reservation);
        when(repository.insertMessage(
            org.mockito.ArgumentMatchers.eq(PROJECT_ID),
            org.mockito.ArgumentMatchers.eq(conversation),
            org.mockito.ArgumentMatchers.eq(sender),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("device:mention-revoked"),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("仅 @ 权限已撤销"),
            org.mockito.ArgumentMatchers.eq(reservation),
            org.mockito.ArgumentMatchers.eq(List.of(mention))
        )).thenReturn(new StoredMessage(
            72L,
            "msg_ffffffffffffffffffffffffffffffff",
            CONVERSATION_ID,
            sender,
            "device:mention-revoked",
            "a".repeat(64),
            "仅 @ 权限已撤销",
            8,
            NOW,
            List.of(mention.publicId())
        ));
        var service = newService(
            new CollaborationMessagingProperties(),
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization
        );
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(context().userId()),
            "CHAT:MENTION:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of());

        assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender,
            CONVERSATION_ID,
            "device:mention-revoked",
            "a".repeat(64),
            "仅 @ 权限已撤销",
            List.of(mention)
        ))).isInstanceOfSatisfying(BusinessException.class, exception -> {
            org.assertj.core.api.Assertions.assertThat(exception.getCode())
                .isEqualTo("COLLAB_ACTION_FORBIDDEN");
            org.assertj.core.api.Assertions.assertThat(exception.getStatus().value())
                .isEqualTo(403);
        });

        verify(repository, never()).insertMessage(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void disabledMentionIsRejectedAfterTheWholeLockSetIsAcquired() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        Member sender = actor();
        Member mention = new Member(
            22L,
            "mbr_ffffffffffffffffffffffffffffffff",
            8L,
            "李工",
            1,
            NOW.minusSeconds(60)
        );
        Conversation conversation = discussion();
        stubLocks(repository, context().memberAuthVersion(), sender, mention);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, sender.id()))
            .thenReturn(Optional.of(sender));
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, sender))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            conversation.id(),
            sender,
            "device:mention-disabled"
        )).thenReturn(Optional.empty());
        when(repository.findLockedActiveInternalMember(PROJECT_ID, mention.id()))
            .thenReturn(Optional.empty());
        var service = newService(
            new CollaborationMessagingProperties(),
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization
        );

        assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender,
            CONVERSATION_ID,
            "device:mention-disabled",
            "a".repeat(64),
            "被 @ 员工已停用",
            List.of(mention)
        ))).isInstanceOfSatisfying(BusinessException.class, exception -> {
            org.assertj.core.api.Assertions.assertThat(exception.getCode())
                .isEqualTo("COLLAB_MESSAGE_MENTION_INVALID");
            org.assertj.core.api.Assertions.assertThat(exception.getStatus().value())
                .isEqualTo(400);
        });

        verify(repository, never()).insertMessage(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void directSendRejectsAChatViewRevokedCounterpartBeforeConversationOrSequenceWrites() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectSpaceRepository spaces = mock(ProjectSpaceRepository.class);
        CoreProjectMembershipSource coreMemberships = mock(CoreProjectMembershipSource.class);
        Member sender = actor();
        Member target = new Member(
            22L,
            "mbr_ffffffffffffffffffffffffffffffff",
            8L,
            "李工",
            1,
            NOW.minusSeconds(60)
        );
        when(spaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        when(coreMemberships.lockActiveProjectMembersInOrder(
            PROJECT_ID,
            List.of(sender.userId(), target.userId())
        )).thenReturn(List.of(
            new CoreProjectMemberRole(sender.userId(), "DELIVERY_ENGINEER"),
            new CoreProjectMemberRole(target.userId(), "PROJECT_VIEWER")
        ));
        stubLocks(repository, context().memberAuthVersion(), sender, target);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, sender.id()))
            .thenReturn(Optional.of(sender));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(sender.userId(), target.userId()),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(sender.userId()));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(sender.userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(sender.userId()));
        var service = newService(
            new CollaborationMessagingProperties(),
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization,
            spaces,
            coreMemberships
        );

        assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender,
            CONVERSATION_ID,
            "device:target-revoked",
            "a".repeat(64),
            "不可写入",
            List.of(),
            new CollaborationMessageWriteService.DirectParticipantSnapshot(
                target,
                sender.id(),
                target.id()
            )
        ))).isInstanceOfSatisfying(BusinessException.class, exception -> {
            org.assertj.core.api.Assertions.assertThat(exception.getCode())
                .isEqualTo("COLLAB_CONVERSATION_NOT_FOUND");
            org.assertj.core.api.Assertions.assertThat(exception.getStatus().value())
                .isEqualTo(404);
        });

        verify(repository, never()).findLockedDirectConversation(
            PROJECT_ID,
            CONVERSATION_ID,
            sender.id(),
            target.id()
        );
        verify(repository, never()).reserveNextSequence(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
        verify(repository, never()).insertMessage(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void directSendLocksExactConversationThenBothParticipantsBeforeIdempotencyAndSequence() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectSpaceRepository spaces = mock(ProjectSpaceRepository.class);
        CoreProjectMembershipSource coreMemberships = mock(CoreProjectMembershipSource.class);
        Member sender = actor();
        Member target = new Member(
            22L,
            "mbr_ffffffffffffffffffffffffffffffff",
            8L,
            "李工",
            1,
            NOW.minusSeconds(60)
        );
        Conversation direct = new Conversation(
            32L,
            CONVERSATION_ID,
            Conversation.Type.DIRECT,
            7,
            sender.id(),
            target.id()
        );
        when(spaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        when(coreMemberships.lockActiveProjectMembersInOrder(
            PROJECT_ID,
            List.of(sender.userId(), target.userId())
        )).thenReturn(List.of(
            new CoreProjectMemberRole(sender.userId(), "DELIVERY_ENGINEER"),
            new CoreProjectMemberRole(target.userId(), "PROJECT_VIEWER")
        ));
        stubLocks(repository, context().memberAuthVersion(), sender, target);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, sender.id()))
            .thenReturn(Optional.of(sender));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, target.id()))
            .thenReturn(Optional.of(target));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(sender.userId(), target.userId()),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(sender.userId(), target.userId()));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(sender.userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(sender.userId()));
        when(repository.findLockedDirectConversation(
            PROJECT_ID,
            CONVERSATION_ID,
            sender.id(),
            target.id()
        )).thenReturn(Optional.of(direct));
        when(repository.lockActiveParticipantsInOrder(
            PROJECT_ID,
            direct.id(),
            List.of(sender.id(), target.id())
        )).thenReturn(List.of(
            new LockedParticipant(sender.id(), sender.messagingEpisode()),
            new LockedParticipant(target.id(), target.messagingEpisode())
        ));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            direct.id(),
            sender,
            "device:direct-lock-order"
        )).thenReturn(Optional.empty());
        when(repository.countMessagesInWindow(PROJECT_ID, sender, 10)).thenReturn(10);
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
        properties.setMessagesPerTenSeconds(10);
        var service = newService(
            properties,
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization,
            spaces,
            coreMemberships
        );

        assertThatThrownBy(() -> service.execute(new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender,
            CONVERSATION_ID,
            "device:direct-lock-order",
            "a".repeat(64),
            "锁序",
            List.of(),
            new CollaborationMessageWriteService.DirectParticipantSnapshot(
                target,
                sender.id(),
                target.id()
            )
        ))).isInstanceOf(MessagingRateLimitException.class);

        var ordered = inOrder(repository);
        ordered.verify(repository).lockInternalMembersInOrder(
            PROJECT_ID,
            List.of(sender.id(), target.id())
        );
        ordered.verify(repository).findLockedActiveInternalMember(PROJECT_ID, sender.id());
        ordered.verify(repository).findLockedActiveInternalMember(PROJECT_ID, target.id());
        ordered.verify(repository).findLockedDirectConversation(
            PROJECT_ID,
            CONVERSATION_ID,
            sender.id(),
            target.id()
        );
        ordered.verify(repository).lockActiveParticipantsInOrder(
            PROJECT_ID,
            direct.id(),
            List.of(sender.id(), target.id())
        );
        ordered.verify(repository).findIdempotentMessage(
            PROJECT_ID,
            direct.id(),
            sender,
            "device:direct-lock-order"
        );
    }

    private static WorkspaceAccessContext context() {
        return new WorkspaceAccessContext(
            1L,
            7L,
            PROJECT_ID,
            21L,
            ProjectMembership.MemberType.INTERNAL,
            3,
            NOW.plusSeconds(600)
        );
    }

    private static CollaborationMessageWriteService newService(
        CollaborationMessagingProperties properties,
        MessagingRepository repository,
        MessagingPublicIdGenerator publicIds,
        Clock clock,
        ProjectAuditService audit,
        ProjectAuthorizationApplicationService authorization
    ) {
        ProjectSpaceRepository spaces = mock(ProjectSpaceRepository.class);
        CoreProjectMembershipSource coreMemberships = mock(CoreProjectMembershipSource.class);
        when(spaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        when(coreMemberships.lockActiveProjectMembersInOrder(
            org.mockito.ArgumentMatchers.eq(PROJECT_ID),
            org.mockito.ArgumentMatchers.anyList()
        )).thenAnswer(invocation -> ((List<Long>) invocation.getArgument(1)).stream()
            .map(userId -> new CoreProjectMemberRole(userId, "PROJECT_VIEWER"))
            .toList());
        when(authorization.listAllowedUserIds(
            org.mockito.ArgumentMatchers.eq(PROJECT_ID),
            org.mockito.ArgumentMatchers.anyCollection(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.eq("PROJECT")
        )).thenAnswer(invocation -> Set.copyOf(
            (java.util.Collection<Long>) invocation.getArgument(1)
        ));
        return new CollaborationMessageWriteService(
            properties,
            repository,
            publicIds,
            clock,
            audit,
            authorization,
            spaces,
            coreMemberships
        );
    }

    private static CollaborationMessageWriteService newService(
        CollaborationMessagingProperties properties,
        MessagingRepository repository,
        MessagingPublicIdGenerator publicIds,
        Clock clock,
        ProjectAuditService audit,
        ProjectAuthorizationApplicationService authorization,
        ProjectSpaceRepository spaces,
        CoreProjectMembershipSource coreMemberships
    ) {
        return new CollaborationMessageWriteService(
            properties,
            repository,
            publicIds,
            clock,
            audit,
            authorization,
            spaces,
            coreMemberships
        );
    }

    private static void stubLocks(
        MessagingRepository repository,
        long actorAuthVersion,
        Member... members
    ) {
        List<Long> userIds = java.util.Arrays.stream(members)
            .map(Member::userId)
            .distinct()
            .sorted()
            .toList();
        List<Long> memberIds = java.util.Arrays.stream(members)
            .map(Member::id)
            .distinct()
            .sorted()
            .toList();
        when(repository.lockCoreUsersInOrder(userIds)).thenReturn(userIds);
        when(repository.lockInternalMembersInOrder(PROJECT_ID, memberIds)).thenReturn(
            memberIds.stream()
                .map(memberId -> new LockedMember(
                    memberId,
                    memberId.equals(actor().id()) ? actorAuthVersion : 1
                ))
                .toList()
        );
    }

    private static Member actor() {
        return new Member(
            21L,
            "mbr_0123456789abcdef0123456789abcdef",
            7L,
            "张工",
            2,
            NOW.minusSeconds(60)
        );
    }

    private static Conversation discussion() {
        return new Conversation(
            31L,
            CONVERSATION_ID,
            Conversation.Type.PROJECT_DISCUSSION,
            7,
            null,
            null
        );
    }
}
