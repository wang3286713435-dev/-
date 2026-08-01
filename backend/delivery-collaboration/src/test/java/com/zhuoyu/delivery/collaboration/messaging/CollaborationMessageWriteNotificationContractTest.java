package com.zhuoyu.delivery.collaboration.messaging;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.SequenceReservation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CollaborationMessageWriteNotificationContractTest {

    private static final Long PROJECT_ID = 503L;
    private static final Instant NOW = Instant.parse("2026-07-31T09:00:00Z");

    @Test
    void registersOutboxInsideTheSuccessfulMessageWritePath() {
        Fixture fixture = fixture(Optional.empty());

        fixture.service().execute(command());

        verify(fixture.outbox()).register(
            PROJECT_ID,
            fixture.conversation(),
            fixture.sender(),
            fixture.created(),
            List.of()
        );
    }

    @Test
    void idempotentReplayDoesNotRegisterAnotherNotification() {
        StoredMessage existing = message();
        Fixture fixture = fixture(Optional.of(existing));

        fixture.service().execute(command());

        verify(fixture.outbox(), never()).register(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    private static Fixture fixture(Optional<StoredMessage> existing) {
        MessagingRepository repository = mock(MessagingRepository.class);
        MessageNotificationOutboxPort outbox = mock(MessageNotificationOutboxPort.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        CoreProjectMembershipSource coreMemberships =
            mock(CoreProjectMembershipSource.class);
        Member sender = sender();
        Conversation conversation = conversation();
        StoredMessage created = message();
        when(repository.lockCoreUsersInOrder(List.of(sender.userId())))
            .thenReturn(List.of(sender.userId()));
        when(repository.lockInternalMembersInOrder(PROJECT_ID, List.of(sender.id())))
            .thenReturn(List.of(new LockedMember(sender.id(), context().memberAuthVersion())));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, sender.id()))
            .thenReturn(Optional.of(sender));
        when(projectSpaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 101L, NOW)
        ));
        when(coreMemberships.lockActiveProjectMembersInOrder(
            PROJECT_ID,
            List.of(sender.userId())
        )).thenReturn(List.of(
            new CoreProjectMemberRole(sender.userId(), "PROJECT_VIEWER")
        ));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(sender.userId()),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(sender.userId()));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(sender.userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(sender.userId()));
        when(repository.findVisibleConversation(PROJECT_ID, conversation.publicId(), sender))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            conversation.id(),
            sender,
            command().clientMessageKey()
        )).thenReturn(existing);
        when(repository.countMessagesInWindow(PROJECT_ID, sender, 10)).thenReturn(0);
        when(repository.countMessagesInWindow(PROJECT_ID, sender, 60)).thenReturn(0);
        when(repository.reserveNextSequence(PROJECT_ID, conversation.id()))
            .thenReturn(new SequenceReservation(1, NOW));
        when(repository.insertMessage(
            PROJECT_ID,
            conversation,
            sender,
            "msg_0123456789abcdef0123456789abcdef",
            command().clientMessageKey(),
            command().requestDigest(),
            command().body(),
            new SequenceReservation(1, NOW),
            List.of()
        )).thenReturn(created);
        MessagingPublicIdGenerator publicIds = mock(MessagingPublicIdGenerator.class);
        when(publicIds.messageId()).thenReturn(
            "msg_0123456789abcdef0123456789abcdef"
        );
        var service = new CollaborationMessageWriteService(
            new CollaborationMessagingProperties(),
            repository,
            publicIds,
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            authorization,
            projectSpaces,
            coreMemberships,
            outbox
        );
        return new Fixture(service, outbox, sender, conversation, created);
    }

    private static CollaborationMessageWriteService.Command command() {
        return new CollaborationMessageWriteService.Command(
            PROJECT_ID,
            context(),
            sender(),
            conversation().publicId(),
            "mobile:message-1",
            "a".repeat(64),
            "消息正文",
            List.of()
        );
    }

    private static WorkspaceAccessContext context() {
        return new WorkspaceAccessContext(
            null,
            101L,
            PROJECT_ID,
            11L,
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
            "发送人",
            5,
            NOW.minusSeconds(300)
        );
    }

    private static Conversation conversation() {
        return new Conversation(
            91L,
            "cnv_0123456789abcdef0123456789abcdef",
            Conversation.Type.PROJECT_DISCUSSION,
            0,
            null,
            null
        );
    }

    private static StoredMessage message() {
        return new StoredMessage(
            301L,
            "msg_0123456789abcdef0123456789abcdef",
            conversation().publicId(),
            sender(),
            "mobile:message-1",
            "a".repeat(64),
            "消息正文",
            1,
            NOW,
            List.of()
        );
    }

    private record Fixture(
        CollaborationMessageWriteService service,
        MessageNotificationOutboxPort outbox,
        Member sender,
        Conversation conversation,
        StoredMessage created
    ) {
    }
}
