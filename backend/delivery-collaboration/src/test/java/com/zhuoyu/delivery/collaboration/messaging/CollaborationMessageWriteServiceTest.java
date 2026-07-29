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
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.SequenceReservation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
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
            var service = new CollaborationMessageWriteService(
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
        var service = new CollaborationMessageWriteService(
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
        ordered.verify(repository).lockCoreUsersInOrder(List.of(sender.userId()));
        ordered.verify(repository).lockInternalMembersInOrder(
            PROJECT_ID,
            List.of(sender.id())
        );
        ordered.verify(repository).findLockedActiveInternalMember(PROJECT_ID, sender.id());
        ordered.verify(authorization).requireAllowed(
            context().userId(),
            PROJECT_ID,
            "CHAT:SEND:PROJECT",
            "PROJECT"
        );
        ordered.verify(repository).findVisibleConversation(PROJECT_ID, CONVERSATION_ID, sender);
    }

    @Test
    void staleMemberAuthVersionIsAStableUnauthorizedResponseBeforeAnyWrite() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        Member sender = actor();
        stubLocks(repository, context().memberAuthVersion() + 1, sender);
        var service = new CollaborationMessageWriteService(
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
        verify(authorization, never()).requireAllowed(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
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
        var service = new CollaborationMessageWriteService(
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
        doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "revoked",
            org.springframework.http.HttpStatus.FORBIDDEN
        )).when(authorization).requireAllowed(
            context().userId(),
            PROJECT_ID,
            "CHAT:SEND:PROJECT",
            "PROJECT"
        );
        var service = new CollaborationMessageWriteService(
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
        doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "mention revoked",
            org.springframework.http.HttpStatus.FORBIDDEN
        )).when(authorization).requireAllowed(
            context().userId(),
            PROJECT_ID,
            "CHAT:MENTION:PROJECT",
            "PROJECT"
        );
        var service = new CollaborationMessageWriteService(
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
        var service = new CollaborationMessageWriteService(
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
