package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ConversationView;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ReadPosition;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CollaborationConversationWriteServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");
    private static final String CONVERSATION_ID = "cnv_0123456789abcdef0123456789abcdef";

    private final MessagingRepository repository = mock(MessagingRepository.class);
    private final ProjectAuthorizationApplicationService authorization =
        mock(ProjectAuthorizationApplicationService.class);
    private final ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
    private final CoreProjectMembershipSource coreMemberships =
        mock(CoreProjectMembershipSource.class);
    private final CollaborationConversationWriteService service =
        new CollaborationConversationWriteService(
            repository,
            authorization,
            projectSpaces,
            coreMemberships
        );

    @Test
    void directConversationRejectsAnActorWhoseMembershipEpisodeChangedAfterPreflight() {
        Member preflightActor = actor(2);
        Member target = target();
        stubLocks(context().memberAuthVersion(), preflightActor, target);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, preflightActor.id()))
            .thenReturn(Optional.of(actor(3)));

        assertThatThrownBy(() -> service.openDirect(
            new CollaborationConversationWriteService.OpenDirectCommand(
                PROJECT_ID,
                context(),
                preflightActor,
                target
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_CONVERSATION_NOT_FOUND");
            assertThat(exception.getStatus().value()).isEqualTo(404);
        });

        verify(coreMemberships).lockActiveProjectMembersInOrder(
            PROJECT_ID,
            List.of(7L, 8L)
        );
        verify(repository).lockInternalMembersInOrder(PROJECT_ID, List.of(21L, 22L));
        verify(repository, never()).findActiveInternalMember(PROJECT_ID, target.publicId());
        verify(repository, never()).openDirect(any(), any(), any());
    }

    @Test
    void directConversationLocksProjectCoreAuthorizationsAndMembersBeforeAuthorizationChecks() {
        ProjectSpaceRepository spaces = mock(ProjectSpaceRepository.class);
        CoreProjectMembershipSource coreMemberships = mock(CoreProjectMembershipSource.class);
        Member actor = actor(2);
        Member target = target();
        Conversation conversation = new Conversation(
            41L,
            CONVERSATION_ID,
            Conversation.Type.DIRECT,
            0,
            actor.id(),
            target.id()
        );
        when(spaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        when(coreMemberships.lockActiveProjectMembersInOrder(
            PROJECT_ID,
            List.of(actor.userId(), target.userId())
        )).thenReturn(List.of(
            new CoreProjectMemberRole(actor.userId(), "DELIVERY_ENGINEER"),
            new CoreProjectMemberRole(target.userId(), "PROJECT_VIEWER")
        ));
        stubLocks(context().memberAuthVersion(), actor, target);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actor.id()))
            .thenReturn(Optional.of(actor));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, target.id()))
            .thenReturn(Optional.of(target));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(actor.userId(), target.userId()),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(actor.userId(), target.userId()));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(actor.userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(actor.userId()));
        when(repository.openDirect(PROJECT_ID, actor, target)).thenReturn(conversation);
        when(repository.describeVisibleConversation(PROJECT_ID, conversation, actor))
            .thenReturn(new ConversationView(conversation, target, null, 0, 0, 0));
        var orderedService = new CollaborationConversationWriteService(
            repository,
            authorization,
            spaces,
            coreMemberships
        );

        orderedService.openDirect(new CollaborationConversationWriteService.OpenDirectCommand(
            PROJECT_ID,
            context(),
            actor,
            target
        ));

        var ordered = inOrder(spaces, coreMemberships, repository, authorization);
        ordered.verify(spaces).findByProjectIdForUpdate(PROJECT_ID);
        ordered.verify(coreMemberships).lockActiveProjectMembersInOrder(
            PROJECT_ID,
            List.of(actor.userId(), target.userId())
        );
        ordered.verify(authorization).listAllowedUserIds(
            PROJECT_ID,
            List.of(actor.userId(), target.userId()),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );
        ordered.verify(authorization).listAllowedUserIds(
            PROJECT_ID,
            List.of(actor.userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        );
        ordered.verify(repository).lockInternalMembersInOrder(
            PROJECT_ID,
            List.of(actor.id(), target.id())
        );
        ordered.verify(repository).findLockedActiveInternalMember(PROJECT_ID, actor.id());
        ordered.verify(repository).findLockedActiveInternalMember(PROJECT_ID, target.id());
        ordered.verify(repository).openDirect(PROJECT_ID, actor, target);
    }

    @Test
    void directConversationRejectsATargetRemovedAfterPreflight() {
        Member actor = actor(2);
        Member target = target();
        stubLocks(context().memberAuthVersion(), actor, target);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actor.id()))
            .thenReturn(Optional.of(actor));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, target.id()))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.openDirect(
            new CollaborationConversationWriteService.OpenDirectCommand(
                PROJECT_ID,
                context(),
                actor,
                target
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_MEMBER_NOT_FOUND");
            assertThat(exception.getStatus().value()).isEqualTo(404);
        });

        verify(repository, never()).openDirect(any(), any(), any());
    }

    @Test
    void readAdvanceRevalidatesTheActorConversationAndMessageInsideOneShortTransaction() {
        Member actor = actor(2);
        Conversation conversation = new Conversation(
            31L,
            CONVERSATION_ID,
            Conversation.Type.PROJECT_DISCUSSION,
            7,
            null,
            null
        );
        StoredMessage message = new StoredMessage(
            71L,
            "msg_0123456789abcdef0123456789abcdef",
            CONVERSATION_ID,
            actor,
            "device-1:message-1",
            "digest",
            "现场检查完成",
            7,
            NOW.minusSeconds(2),
            List.of()
        );
        ReadPosition position = new ReadPosition(message, 7, NOW);
        stubLocks(context().memberAuthVersion(), actor);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actor.id()))
            .thenReturn(Optional.of(actor));
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor))
            .thenReturn(Optional.of(conversation));
        when(repository.findMessageByPublicId(
            PROJECT_ID,
            conversation,
            actor,
            message.publicId()
        )).thenReturn(Optional.of(message));
        when(repository.advanceReadPosition(
            PROJECT_ID,
            conversation,
            actor,
            message,
            NOW
        )).thenReturn(position);

        var result = service.advanceReadPosition(
            new CollaborationConversationWriteService.AdvanceReadCommand(
                PROJECT_ID,
                context(),
                actor,
                CONVERSATION_ID,
                message.publicId(),
                NOW
            )
        );

        assertThat(result.position()).isEqualTo(position);
        var ordered = inOrder(repository, authorization);
        ordered.verify(repository).lockCoreUsersInOrder(List.of(actor.userId()));
        ordered.verify(repository).lockInternalMembersInOrder(
            PROJECT_ID,
            List.of(actor.id())
        );
        ordered.verify(repository).findLockedActiveInternalMember(PROJECT_ID, actor.id());
        ordered.verify(authorization).requireAllowed(
            context().userId(),
            PROJECT_ID,
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );
        ordered.verify(repository).findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor);
        ordered.verify(repository).findMessageByPublicId(
            PROJECT_ID,
            conversation,
            actor,
            message.publicId()
        );
        ordered.verify(repository).advanceReadPosition(
            PROJECT_ID,
            conversation,
            actor,
            message,
            NOW
        );
    }

    @Test
    void directConversationRejectsAStaleWorkspaceAuthVersionWith401() {
        Member actor = actor(2);
        Member target = target();
        stubLocks(context().memberAuthVersion() + 1, actor, target);

        assertThatThrownBy(() -> service.openDirect(
            new CollaborationConversationWriteService.OpenDirectCommand(
                PROJECT_ID,
                context(),
                actor,
                target
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLABORATION_SESSION_INVALID");
            assertThat(exception.getStatus().value()).isEqualTo(401);
        });

        verify(repository, never()).findLockedActiveInternalMember(PROJECT_ID, actor.id());
        verify(repository, never()).openDirect(any(), any(), any());
    }

    @Test
    void readAdvanceMapsMissingLockedMemberToStable404() {
        Member actor = actor(2);
        when(repository.lockCoreUsersInOrder(List.of(actor.userId())))
            .thenReturn(List.of(actor.userId()));
        when(repository.lockInternalMembersInOrder(PROJECT_ID, List.of(actor.id())))
            .thenReturn(List.of());

        assertThatThrownBy(() -> service.advanceReadPosition(
            new CollaborationConversationWriteService.AdvanceReadCommand(
                PROJECT_ID,
                context(),
                actor,
                CONVERSATION_ID,
                "msg_0123456789abcdef0123456789abcdef",
                NOW
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_CONVERSATION_NOT_FOUND");
            assertThat(exception.getStatus().value()).isEqualTo(404);
        });
    }

    @Test
    void directConversationRechecksChatSendAfterTheMemberLock() {
        Member actor = actor(2);
        Member target = target();
        stubLocks(context().memberAuthVersion(), actor, target);
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actor.id()))
            .thenReturn(Optional.of(actor));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(context().userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of());

        assertThatThrownBy(() -> service.openDirect(
            new CollaborationConversationWriteService.OpenDirectCommand(
                PROJECT_ID,
                context(),
                actor,
                target
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN");
            assertThat(exception.getStatus().value()).isEqualTo(403);
        });

        verify(repository, never()).findActiveInternalMember(
            PROJECT_ID,
            "mbr_ffffffffffffffffffffffffffffffff"
        );
        verify(repository, never()).openDirect(any(), any(), any());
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

    private void stubLocks(long actorAuthVersion, Member... members) {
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
        when(projectSpaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        when(coreMemberships.lockActiveProjectMembersInOrder(PROJECT_ID, userIds))
            .thenReturn(java.util.Arrays.stream(members)
                .map(member -> new CoreProjectMemberRole(member.userId(), "PROJECT_VIEWER"))
                .toList());
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            userIds,
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        )).thenReturn(Set.copyOf(userIds));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(context().userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of(context().userId()));
        when(repository.lockInternalMembersInOrder(PROJECT_ID, memberIds)).thenReturn(
            memberIds.stream()
                .map(memberId -> new LockedMember(
                    memberId,
                    memberId.equals(21L) ? actorAuthVersion : 1
                ))
                .toList()
        );
        when(repository.lockCoreUsersInOrder(userIds)).thenReturn(userIds);
    }

    private static Member target() {
        return new Member(
            22L,
            "mbr_ffffffffffffffffffffffffffffffff",
            8L,
            "李工",
            1,
            NOW.minusSeconds(60)
        );
    }

    private static Member actor(long episode) {
        return new Member(
            21L,
            "mbr_0123456789abcdef0123456789abcdef",
            7L,
            "张工",
            episode,
            NOW.minusSeconds(60)
        );
    }
}
