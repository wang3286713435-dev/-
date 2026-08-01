package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedParticipant;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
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
import org.mockito.InOrder;

class CollaborationDirectMentionNotificationContractTest {

    private static final Long PROJECT_ID = 503L;
    private static final Instant NOW = Instant.parse("2026-07-31T09:00:00Z");
    private static final String CONVERSATION_ID =
        "cnv_0123456789abcdef0123456789abcdef";

    @Test
    void directCounterpartMentionPublishesOneMessageAuditAndNotificationInOrder() {
        Fixture fixture = successfulFixture(Optional.empty());

        var result = fixture.service().execute(command(List.of(target())));

        assertThat(result.deduplicated()).isFalse();
        assertThat(result.message().mentionedMemberPublicIds())
            .containsExactly(target().publicId());
        InOrder order = inOrder(fixture.repository(), fixture.audit(), fixture.outbox());
        order.verify(fixture.repository()).reserveNextSequence(
            PROJECT_ID,
            directConversation().id()
        );
        order.verify(fixture.repository()).insertMessage(
            PROJECT_ID,
            directConversation(),
            sender(),
            "msg_0123456789abcdef0123456789abcdef",
            "mobile:direct-mention",
            "a".repeat(64),
            "@李工 请确认",
            new SequenceReservation(1, NOW),
            List.of(target())
        );
        order.verify(fixture.audit()).recordOpaque(
            eq(PROJECT_ID),
            eq(sender().userId()),
            eq(ProjectAuditService.Action.MESSAGE_SEND),
            eq(ProjectAuditService.Target.COLLABORATION_MESSAGE),
            eq(createdMessage().publicId()),
            any()
        );
        order.verify(fixture.outbox()).register(
            PROJECT_ID,
            directConversation(),
            sender(),
            createdMessage(),
            List.of(target())
        );
    }

    @Test
    void idempotentDirectMentionReplayDoesNotPublishAnotherNotification() {
        Fixture fixture = successfulFixture(Optional.of(createdMessage()));

        var result = fixture.service().execute(command(List.of(target())));

        assertThat(result.deduplicated()).isTrue();
        verify(fixture.repository(), never()).reserveNextSequence(any(), any());
        verify(fixture.repository(), never()).insertMessage(
            any(), any(), any(), any(), any(), any(), any(), any(), any()
        );
        verify(fixture.outbox(), never()).register(any(), any(), any(), any(), any());
        verify(fixture.audit(), never()).recordOpaque(
            any(), any(), any(), any(), anyString(), any()
        );
    }

    @Test
    void revokedDirectCounterpartLeavesEveryWriteLedgerUntouched() {
        Fixture fixture = baseFixture();
        when(fixture.coreMemberships().lockActiveProjectMembersInOrder(
            PROJECT_ID,
            List.of(sender().userId(), target().userId())
        )).thenReturn(List.of(
            new CoreProjectMemberRole(sender().userId(), "PROJECT_VIEWER")
        ));

        assertThatThrownBy(() -> fixture.service().execute(command(List.of(target()))))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo(
                    "COLLAB_CONVERSATION_NOT_FOUND"
                )
            );

        verify(fixture.repository(), never()).findLockedDirectConversation(
            any(), anyString(), any(), any()
        );
        verify(fixture.repository(), never()).reserveNextSequence(any(), any());
        verify(fixture.repository(), never()).insertMessage(
            any(), any(), any(), any(), any(), any(), any(), any(), any()
        );
        verify(fixture.outbox(), never()).register(any(), any(), any(), any(), any());
        verify(fixture.audit(), never()).recordOpaque(
            any(), any(), any(), any(), anyString(), any()
        );
    }

    @Test
    void thirdMemberCannotBeSmuggledIntoDirectMentionRecipients() {
        Fixture fixture = baseFixture();
        Member third = new Member(
            33L,
            "mbr_eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
            303L,
            "王工",
            1,
            NOW.minusSeconds(300)
        );

        assertThatThrownBy(() -> fixture.service().execute(command(List.of(third))))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo(
                    "COLLAB_MESSAGE_MENTION_INVALID"
                )
            );

        verify(fixture.coreMemberships(), never()).lockProjectForShare(any());
        verify(fixture.repository(), never()).reserveNextSequence(any(), any());
        verify(fixture.outbox(), never()).register(any(), any(), any(), any(), any());
    }

    @Test
    void senderCannotMentionSelfInDirectConversation() {
        Fixture fixture = baseFixture();

        assertThatThrownBy(() -> fixture.service().execute(command(List.of(sender()))))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo(
                    "COLLAB_MESSAGE_MENTION_INVALID"
                )
            );

        verify(fixture.coreMemberships(), never()).lockProjectForShare(any());
        verify(fixture.repository(), never()).reserveNextSequence(any(), any());
        verify(fixture.outbox(), never()).register(any(), any(), any(), any(), any());
    }

    @Test
    void mentionPermissionRevokedAfterPreflightLeavesEveryWriteLedgerUntouched() {
        Fixture fixture = successfulFixture(Optional.empty());
        when(fixture.authorization().listAllowedUserIds(
            PROJECT_ID,
            List.of(sender().userId()),
            "CHAT:MENTION:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of());

        assertThatThrownBy(() -> fixture.service().execute(command(List.of(target()))))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN")
            );

        verify(fixture.repository(), never()).findLockedDirectConversation(
            any(), anyString(), any(), any()
        );
        verify(fixture.repository(), never()).reserveNextSequence(any(), any());
        verify(fixture.repository(), never()).insertMessage(
            any(), any(), any(), any(), any(), any(), any(), any(), any()
        );
        verify(fixture.outbox(), never()).register(any(), any(), any(), any(), any());
        verify(fixture.audit(), never()).recordOpaque(
            any(), any(), any(), any(), anyString(), any()
        );
    }

    private static Fixture successfulFixture(Optional<StoredMessage> existing) {
        Fixture fixture = baseFixture();
        when(fixture.coreMemberships().lockActiveProjectMembersInOrder(
            PROJECT_ID,
            List.of(sender().userId(), target().userId())
        )).thenReturn(List.of(
            new CoreProjectMemberRole(sender().userId(), "DELIVERY_ENGINEER"),
            new CoreProjectMemberRole(target().userId(), "PROJECT_VIEWER")
        ));
        when(fixture.authorization().listAllowedUserIds(
            eq(PROJECT_ID),
            any(),
            anyString(),
            eq("PROJECT")
        )).thenAnswer(invocation -> Set.copyOf(invocation.getArgument(1)));
        when(fixture.repository().lockInternalMembersInOrder(
            PROJECT_ID,
            List.of(sender().id(), target().id())
        )).thenReturn(List.of(
            new LockedMember(sender().id(), context().memberAuthVersion()),
            new LockedMember(target().id(), 1)
        ));
        when(fixture.repository().findLockedActiveInternalMember(
            PROJECT_ID,
            sender().id()
        )).thenReturn(Optional.of(sender()));
        when(fixture.repository().findLockedActiveInternalMember(
            PROJECT_ID,
            target().id()
        )).thenReturn(Optional.of(target()));
        when(fixture.repository().findLockedDirectConversation(
            PROJECT_ID,
            CONVERSATION_ID,
            sender().id(),
            target().id()
        )).thenReturn(Optional.of(directConversation()));
        when(fixture.repository().lockActiveParticipantsInOrder(
            PROJECT_ID,
            directConversation().id(),
            List.of(sender().id(), target().id())
        )).thenReturn(List.of(
            new LockedParticipant(sender().id(), sender().messagingEpisode()),
            new LockedParticipant(target().id(), target().messagingEpisode())
        ));
        when(fixture.repository().findIdempotentMessage(
            PROJECT_ID,
            directConversation().id(),
            sender(),
            "mobile:direct-mention"
        )).thenReturn(existing);
        when(fixture.repository().countMessagesInWindow(PROJECT_ID, sender(), 10))
            .thenReturn(0);
        when(fixture.repository().countMessagesInWindow(PROJECT_ID, sender(), 60))
            .thenReturn(0);
        when(fixture.repository().reserveNextSequence(
            PROJECT_ID,
            directConversation().id()
        )).thenReturn(new SequenceReservation(1, NOW));
        when(fixture.repository().insertMessage(
            PROJECT_ID,
            directConversation(),
            sender(),
            "msg_0123456789abcdef0123456789abcdef",
            "mobile:direct-mention",
            "a".repeat(64),
            "@李工 请确认",
            new SequenceReservation(1, NOW),
            List.of(target())
        )).thenReturn(createdMessage());
        return fixture;
    }

    private static Fixture baseFixture() {
        MessagingRepository repository = mock(MessagingRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        CoreProjectMembershipSource coreMemberships =
            mock(CoreProjectMembershipSource.class);
        ProjectAuditService audit = mock(ProjectAuditService.class);
        MessageNotificationOutboxPort outbox = mock(MessageNotificationOutboxPort.class);
        MessagingPublicIdGenerator publicIds = mock(MessagingPublicIdGenerator.class);
        when(projectSpaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 101L, NOW)
        ));
        when(publicIds.messageId()).thenReturn(
            "msg_0123456789abcdef0123456789abcdef"
        );
        var service = new CollaborationMessageWriteService(
            new CollaborationMessagingProperties(),
            repository,
            publicIds,
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit,
            authorization,
            projectSpaces,
            coreMemberships,
            outbox
        );
        return new Fixture(
            service,
            repository,
            authorization,
            coreMemberships,
            audit,
            outbox
        );
    }

    private static CollaborationMessageWriteService.Command command(
        List<Member> mentions
    ) {
        return new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender(),
            CONVERSATION_ID,
            "mobile:direct-mention",
            "a".repeat(64),
            "@李工 请确认",
            mentions,
            new CollaborationMessageWriteService.DirectParticipantSnapshot(
                target(),
                sender().id(),
                target().id()
            )
        );
    }

    private static WorkspaceAccessContext context() {
        return new WorkspaceAccessContext(
            null,
            sender().userId(),
            PROJECT_ID,
            sender().id(),
            ProjectMembership.MemberType.INTERNAL,
            3,
            null
        );
    }

    private static Member sender() {
        return new Member(
            11L,
            "mbr_0123456789abcdef0123456789abcdef",
            101L,
            "张工",
            5,
            NOW.minusSeconds(300)
        );
    }

    private static Member target() {
        return new Member(
            22L,
            "mbr_ffffffffffffffffffffffffffffffff",
            202L,
            "李工",
            7,
            NOW.minusSeconds(300)
        );
    }

    private static Conversation directConversation() {
        return new Conversation(
            91L,
            CONVERSATION_ID,
            Conversation.Type.DIRECT,
            0,
            sender().id(),
            target().id()
        );
    }

    private static StoredMessage createdMessage() {
        return new StoredMessage(
            301L,
            "msg_0123456789abcdef0123456789abcdef",
            CONVERSATION_ID,
            sender(),
            "mobile:direct-mention",
            "a".repeat(64),
            "@李工 请确认",
            1,
            NOW,
            List.of(target().publicId())
        );
    }

    private record Fixture(
        CollaborationMessageWriteService service,
        MessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        CoreProjectMembershipSource coreMemberships,
        ProjectAuditService audit,
        MessageNotificationOutboxPort outbox
    ) {
    }
}
