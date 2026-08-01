package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.UnreadSummary;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceProjectReadAccess;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

class CollaborationMessagingServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String CONVERSATION_ID = "cnv_0123456789abcdef0123456789abcdef";
    private static final String MEMBER_ID = "mbr_0123456789abcdef0123456789abcdef";
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");

    private final WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
    private final ProjectAuthorizationApplicationService authorization =
        mock(ProjectAuthorizationApplicationService.class);
    private final MessagingRepository repository = mock(MessagingRepository.class);
    private final MessagingPublicIdGenerator publicIds = mock(MessagingPublicIdGenerator.class);
    private final ProjectAuditService audit = mock(ProjectAuditService.class);
    private final ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
    private final CoreProjectMembershipSource coreMemberships =
        mock(CoreProjectMembershipSource.class);
    private final CollaborationMessagingProperties properties = enabledProperties();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final CollaborationMessageWriteService writeService =
        new CollaborationMessageWriteService(
            properties,
            repository,
            publicIds,
            clock,
            audit,
            authorization,
            projectSpaces,
            coreMemberships
        );
    private final CollaborationConversationWriteService conversationWriteService =
        new CollaborationConversationWriteService(
            repository,
            authorization,
            projectSpaces,
            coreMemberships
        );
    private final CollaborationMessagingService service = new CollaborationMessagingService(
        workspaceAccess,
        authorization,
        new CollaborationMessagingFeatureGate(properties),
        repository,
        new MessagingCursorCodec(properties.getCursorSecret(), properties.getCursorVersion()),
        clock,
        audit,
        writeService,
        conversationWriteService
    );

    @BeforeEach
    void setUpActor() {
        when(workspaceAccess.requireProjectAccess(PROJECT_ID, null)).thenReturn(context());
        when(workspaceAccess.requireProjectReadAccess(PROJECT_ID, null))
            .thenReturn(new WorkspaceProjectReadAccess(context(), false));
        when(repository.ensureActiveInternalMember(PROJECT_ID, 21L)).thenReturn(actor());
        when(projectSpaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        when(coreMemberships.lockActiveProjectMembersInOrder(
            eq(PROJECT_ID),
            org.mockito.ArgumentMatchers.anyList()
        )).thenAnswer(invocation -> ((List<Long>) invocation.getArgument(1)).stream()
            .map(userId -> new CoreProjectMemberRole(userId, "PROJECT_VIEWER"))
            .toList());
        when(authorization.listAllowedUserIds(
            eq(PROJECT_ID),
            org.mockito.ArgumentMatchers.anyCollection(),
            org.mockito.ArgumentMatchers.anyString(),
            eq("PROJECT")
        )).thenAnswer(invocation -> Set.copyOf(
            (java.util.Collection<Long>) invocation.getArgument(1)
        ));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, 21L))
            .thenReturn(Optional.of(actor()));
        when(repository.lockCoreUsersInOrder(org.mockito.ArgumentMatchers.anyList()))
            .thenAnswer(invocation -> List.copyOf(invocation.getArgument(0)));
        when(repository.lockInternalMembersInOrder(
            eq(PROJECT_ID),
            org.mockito.ArgumentMatchers.anyList()
        )).thenAnswer(invocation -> ((List<Long>) invocation.getArgument(1)).stream()
            .map(memberId -> new LockedMember(
                memberId,
                memberId.equals(21L) ? context().memberAuthVersion() : 1
            ))
            .toList());
    }

    @Test
    void sameIdempotencyKeyAndDigestRevalidatesAccessThenReturnsOriginalBeforeRateLimit() {
        Conversation conversation = discussion();
        SendMessageRequest request = new SendMessageRequest(
            "device-1:message-1",
            CollaborationMessageType.TEXT,
            "现场检查完成",
            List.of()
        );
        String digest = MessageRequestDigest.sha256(
            CollaborationMessageType.TEXT,
            request.text(),
            List.of()
        );
        StoredMessage existing = message(digest, request.text());
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            conversation.id(),
            actor(),
            request.clientMessageKey()
        )).thenReturn(Optional.of(existing));

        var response = service.sendMessage(PROJECT_ID, CONVERSATION_ID, null, request);

        assertThat(response.deduplicated()).isTrue();
        assertThat(response.message().sequence()).isEqualTo("7");
        verify(repository).lockInternalMembersInOrder(PROJECT_ID, List.of(actor().id()));
        verify(audit).recordIndependentOpaque(
            eq(PROJECT_ID), eq(7L), eq(ProjectAuditService.Action.MESSAGE_SEND),
            eq(ProjectAuditService.Target.COLLABORATION_MESSAGE),
            eq("msg_0123456789abcdef0123456789abcdef"),
            argThat(details -> "DEDUPLICATED".equals(details.after().get("result")))
        );
        verify(repository, never()).countMessagesInWindow(any(), any(), anyInt());
        verify(repository, never()).reserveNextSequence(any(), any());
    }

    @Test
    void idempotentRetryAfterCommittedRevocationMustRejectInsteadOfReturningOldMessage() {
        Conversation conversation = discussion();
        SendMessageRequest request = new SendMessageRequest(
            "device-1:revoked-retry",
            CollaborationMessageType.TEXT,
            "撤权前已发送",
            List.of()
        );
        String digest = MessageRequestDigest.sha256(
            CollaborationMessageType.TEXT,
            request.text(),
            List.of()
        );
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            conversation.id(),
            actor(),
            request.clientMessageKey()
        )).thenReturn(Optional.of(message(digest, request.text())));
        when(authorization.listAllowedUserIds(
            PROJECT_ID,
            List.of(context().userId()),
            "CHAT:SEND:PROJECT",
            "PROJECT"
        )).thenReturn(Set.of());

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            request
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN");
            assertThat(exception.getStatus().value()).isEqualTo(403);
        });

        verify(repository, never()).lockInternalMembersInOrder(
            PROJECT_ID,
            List.of(actor().id())
        );
        verify(authorization).requireAllowed(
            context().userId(), PROJECT_ID, "CHAT:SEND:PROJECT", "PROJECT"
        );
        verify(audit, never()).recordIndependentOpaque(
            eq(PROJECT_ID),
            eq(context().userId()),
            eq(ProjectAuditService.Action.MESSAGE_SEND),
            eq(ProjectAuditService.Target.COLLABORATION_MESSAGE),
            eq("msg_0123456789abcdef0123456789abcdef"),
            any()
        );
    }

    @Test
    void sameIdempotencyKeyWithDifferentPayloadReturnsStableConflict() {
        Conversation conversation = discussion();
        SendMessageRequest request = new SendMessageRequest(
            "device-1:message-1",
            CollaborationMessageType.TEXT,
            "新的正文",
            List.of()
        );
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(any(), any(), any(), any()))
            .thenReturn(Optional.of(message(
                MessageRequestDigest.sha256(
                    CollaborationMessageType.TEXT,
                    "旧的正文",
                    List.of()
                ),
                "旧的正文"
            )));

        assertThatThrownBy(() -> service.sendMessage(PROJECT_ID, CONVERSATION_ID, null, request))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_MESSAGE_IDEMPOTENCY_CONFLICT");
                assertThat(exception.getStatus().value()).isEqualTo(409);
            });
        verify(repository).lockInternalMembersInOrder(PROJECT_ID, List.of(actor().id()));
        verify(audit).recordIndependentOpaque(
            eq(PROJECT_ID), eq(7L), eq(ProjectAuditService.Action.MESSAGE_SEND),
            eq(ProjectAuditService.Target.COLLABORATION_CONVERSATION),
            eq(CONVERSATION_ID),
            argThat(details -> "IDEMPOTENCY_CONFLICT".equals(details.after().get("result")))
        );
    }

    @Test
    void directConversationRejectsMentionIdsWithoutSilentlyIgnoringThem() {
        Member target = new Member(
            22L,
            "mbr_eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
            8L,
            "李工",
            1,
            NOW.minusSeconds(60)
        );
        Conversation direct = new Conversation(
            32L,
            CONVERSATION_ID,
            Conversation.Type.DIRECT,
            0,
            21L,
            22L
        );
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(direct));
        when(repository.findActiveInternalMemberSnapshot(PROJECT_ID, target.id()))
            .thenReturn(Optional.of(target));
        SendMessageRequest request = new SendMessageRequest(
            "device-1:message-2",
            CollaborationMessageType.TEXT,
            "@张三 请确认",
            List.of("mbr_ffffffffffffffffffffffffffffffff")
        );

        assertThatThrownBy(() -> service.sendMessage(PROJECT_ID, CONVERSATION_ID, null, request))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_MESSAGE_MENTION_INVALID")
            );
        verify(repository, never()).insertMessage(any(), any(), any(), any(), any(), any(), any(),
            any(), any());
    }

    @Test
    void directSendPassesThePreflightCounterpartAndExactMemberPairToTheWriter() {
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
            actor().id(),
            target.id()
        );
        CollaborationMessageWriteService writer = mock(CollaborationMessageWriteService.class);
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(direct));
        when(repository.findActiveInternalMemberSnapshot(PROJECT_ID, target.id()))
            .thenReturn(Optional.of(target));
        when(writer.execute(any())).thenReturn(new CollaborationMessageWriteService.Result(
            direct,
            message(MessageRequestDigest.sha256(
                CollaborationMessageType.TEXT,
                "锁后复核目标",
                List.of()
            ), "锁后复核目标"),
            false
        ));
        CollaborationMessagingService directService = new CollaborationMessagingService(
            workspaceAccess,
            authorization,
            new CollaborationMessagingFeatureGate(properties),
            repository,
            new MessagingCursorCodec(properties.getCursorSecret(), properties.getCursorVersion()),
            clock,
            audit,
            writer,
            conversationWriteService
        );

        directService.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new SendMessageRequest(
                "device:direct-target-snapshot",
                CollaborationMessageType.TEXT,
                "锁后复核目标",
                List.of()
            )
        );

        ArgumentCaptor<CollaborationMessageWriteService.Command> command =
            ArgumentCaptor.forClass(CollaborationMessageWriteService.Command.class);
        verify(writer).execute(command.capture());
        assertThat(command.getValue().directParticipants()).isEqualTo(
            new CollaborationMessageWriteService.DirectParticipantSnapshot(
                target,
                actor().id(),
                target.id()
            )
        );
        verify(repository).findActiveInternalMemberSnapshot(PROJECT_ID, target.id());
        verify(repository, never()).findActiveInternalMember(PROJECT_ID, target.id());
    }

    @Test
    void directTargetRevocationRejectionDoesNotWriteIndependentAudit() {
        Conversation direct = new Conversation(
            32L,
            CONVERSATION_ID,
            Conversation.Type.DIRECT,
            7,
            actor().id(),
            22L
        );
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(direct));

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new SendMessageRequest(
                "device:revoked-direct-target",
                CollaborationMessageType.TEXT,
                "撤权后不得写审计",
                List.of()
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_CONVERSATION_NOT_FOUND")
        );

        verify(audit, never()).recordIndependentOpaque(
            eq(PROJECT_ID),
            eq(context().userId()),
            eq(ProjectAuditService.Action.MESSAGE_SEND),
            any(),
            any(),
            any()
        );
    }

    @Test
    void preReconciledDirectRevocationThatIsAlreadyInvisibleDoesNotWriteIndependentAudit() {
        when(repository.isCurrentActorDirectConversation(
            PROJECT_ID,
            CONVERSATION_ID,
            actor()
        )).thenReturn(true);
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new SendMessageRequest(
                "device:pre-reconciled-direct-revocation",
                CollaborationMessageType.TEXT,
                "撤权投影后不得写审计",
                List.of()
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_CONVERSATION_NOT_FOUND")
        );

        verify(audit, never()).recordIndependentOpaque(
            eq(PROJECT_ID),
            eq(context().userId()),
            eq(ProjectAuditService.Action.MESSAGE_SEND),
            any(),
            any(),
            any()
        );
    }

    @Test
    void unknownConversationStillWritesTheExistingRejectedAudit() {
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new SendMessageRequest(
                "device:unknown-conversation",
                CollaborationMessageType.TEXT,
                "未知对话仍保留安全审计",
                List.of()
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_CONVERSATION_NOT_FOUND")
        );

        verify(audit).recordIndependentOpaque(
            eq(PROJECT_ID),
            eq(context().userId()),
            eq(ProjectAuditService.Action.MESSAGE_SEND),
            eq(ProjectAuditService.Target.COLLABORATION_CONVERSATION),
            eq(CONVERSATION_ID),
            argThat(details -> "REJECTED".equals(details.after().get("result")))
        );
    }

    @Test
    void rateLimitRunsAfterBothIdempotencyChecksAndReturnsRetryWindow() {
        Conversation conversation = discussion();
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(any(), any(), any(), any()))
            .thenReturn(Optional.empty());
        when(repository.countMessagesInWindow(eq(PROJECT_ID), eq(actor()), anyInt()))
            .thenReturn(10);
        SendMessageRequest request = new SendMessageRequest(
            "device-1:message-3",
            CollaborationMessageType.TEXT,
            "请确认",
            List.of()
        );

        assertThatThrownBy(() -> service.sendMessage(PROJECT_ID, CONVERSATION_ID, null, request))
            .isInstanceOfSatisfying(MessagingRateLimitException.class, exception ->
                assertThat(exception.getRetryAfterSeconds()).isEqualTo(10)
            );
        verify(repository).lockInternalMembersInOrder(PROJECT_ID, List.of(actor().id()));
        verify(repository, never()).reserveNextSequence(any(), any());
        verify(audit).recordIndependentOpaque(
            eq(PROJECT_ID), eq(7L), eq(ProjectAuditService.Action.MESSAGE_SEND),
            eq(ProjectAuditService.Target.COLLABORATION_CONVERSATION),
            eq(CONVERSATION_ID),
            argThat(details -> "RATE_LIMITED".equals(details.after().get("result")))
        );
    }

    @Test
    void readPositionAcceptsOnlyOpaqueMessageIdAndCannotAdvanceWithInvisibleOldMessage() {
        Conversation conversation = discussion();
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(conversation));
        when(repository.findMessageByPublicId(
            PROJECT_ID,
            conversation,
            actor(),
            "msg_old_episode"
        )).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateReadPosition(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new ReadPositionRequest("msg_old_episode")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_CONVERSATION_NOT_FOUND")
        );
        verify(repository, never()).advanceReadPosition(any(), any(), any(), any(), any());
    }

    @Test
    void everyRequestUsesWorkspaceThenCentralPermissionBeforeMessagingRepository() {
        when(repository.findProjectDiscussion(PROJECT_ID)).thenReturn(Optional.of(discussion()));
        when(repository.listVisibleConversations(PROJECT_ID, actor(), false, 0, 0, 31))
            .thenReturn(List.of());
        when(repository.maxVisibleMessageId(PROJECT_ID, actor())).thenReturn(0L);

        service.listConversations(PROJECT_ID, null, null, null, 30);

        var ordered = inOrder(workspaceAccess, authorization, repository);
        ordered.verify(workspaceAccess).requireProjectReadAccess(PROJECT_ID, null);
        ordered.verify(authorization).requireAllowed(7L, PROJECT_ID, "CHAT:VIEW:PROJECT", "PROJECT");
        ordered.verify(repository).ensureActiveInternalMember(PROJECT_ID, 21L);
    }

    @Test
    void unreadSummaryAggregatesEveryVisibleConversationWithoutPaging() {
        when(repository.findProjectDiscussion(PROJECT_ID)).thenReturn(Optional.of(discussion()));
        when(repository.countUnreadSummary(PROJECT_ID, actor()))
            .thenReturn(new UnreadSummary(17, 3));

        var response = service.getUnreadSummary(PROJECT_ID, null);

        assertThat(response.projectId()).isEqualTo(PROJECT_ID);
        assertThat(response.unreadCount()).isEqualTo(17);
        assertThat(response.mentionCount()).isEqualTo(3);
        verify(repository).countUnreadSummary(PROJECT_ID, actor());
        verify(repository, never()).listVisibleConversations(
            any(), any(), anyBoolean(), anyLong(), anyLong(), anyInt()
        );
    }

    @Test
    void archivedInternalMemberCanReadHistoricalConversationsWithoutActivePermissionProjection() {
        when(workspaceAccess.requireProjectReadAccess(PROJECT_ID, null))
            .thenReturn(new WorkspaceProjectReadAccess(context(), true));
        when(repository.findArchivedInternalMember(PROJECT_ID, 21L))
            .thenReturn(Optional.of(actor()));
        when(repository.findArchivedProjectDiscussion(PROJECT_ID))
            .thenReturn(Optional.of(discussion()));
        when(repository.listVisibleArchivedConversations(
            PROJECT_ID,
            actor(),
            false,
            0,
            0,
            31
        ))
            .thenReturn(List.of());
        when(repository.maxVisibleArchivedMessageId(PROJECT_ID, actor())).thenReturn(0L);

        var response = service.listConversations(PROJECT_ID, null, null, null, 30);

        assertThat(response.projectId()).isEqualTo(PROJECT_ID);
        verify(authorization, never()).requireAllowed(
            7L,
            PROJECT_ID,
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );
        verify(repository, never()).ensureActiveInternalMember(PROJECT_ID, 21L);
    }

    @Test
    void archivedProjectCannotSendCreateDirectAdvanceReadOrListMentionCandidates() {
        BusinessException archivedWriteDenied = new BusinessException(
            "COLLAB_SESSION_STALE",
            "归档项目只读",
            org.springframework.http.HttpStatus.UNAUTHORIZED
        );
        when(workspaceAccess.requireProjectAccess(PROJECT_ID, null))
            .thenThrow(archivedWriteDenied);

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new SendMessageRequest(
                "device:archived",
                CollaborationMessageType.TEXT,
                "不应发送",
                List.of()
            )
        )).isSameAs(archivedWriteDenied);
        assertThatThrownBy(() -> service.openDirectConversation(
            PROJECT_ID,
            null,
            new MessagingDtos.DirectConversationRequest(
                "mbr_ffffffffffffffffffffffffffffffff"
            )
        )).isSameAs(archivedWriteDenied);
        assertThatThrownBy(() -> service.updateReadPosition(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new ReadPositionRequest("msg_0123456789abcdef0123456789abcdef")
        )).isSameAs(archivedWriteDenied);
        assertThatThrownBy(() -> service.listMentionCandidates(
            PROJECT_ID,
            null,
            "",
            30
        )).isSameAs(archivedWriteDenied);

        verify(repository, never()).openDirect(any(), any(), any());
        verify(repository, never()).advanceReadPosition(any(), any(), any(), any(), any());
        verify(repository, never()).listActiveInternalMembers(any(), any(), any(), anyInt());
        verify(repository, never()).lockCoreUsersInOrder(any());
    }

    @Test
    void openDirectUsesReadOnlyTargetSnapshotAndNeverRunsLegacyDriftReconciliation() {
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
            0,
            actor().id(),
            target.id()
        );
        when(repository.findActiveInternalMemberSnapshot(PROJECT_ID, target.publicId()))
            .thenReturn(Optional.of(target));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, target.id()))
            .thenReturn(Optional.of(target));
        when(repository.openDirect(PROJECT_ID, actor(), target)).thenReturn(direct);
        when(repository.describeVisibleConversation(PROJECT_ID, direct, actor()))
            .thenReturn(new MessagingRepository.ConversationView(
                direct,
                target,
                null,
                0,
                0,
                0
            ));

        var response = service.openDirectConversation(
            PROJECT_ID,
            null,
            new MessagingDtos.DirectConversationRequest(target.publicId())
        );

        assertThat(response.conversation().conversationId()).isEqualTo(CONVERSATION_ID);
        verify(repository).findActiveInternalMemberSnapshot(PROJECT_ID, target.publicId());
        verify(repository, never()).findActiveInternalMember(PROJECT_ID, target.publicId());
    }

    @Test
    void disabledFeatureReturns403BeforeAnyMessagingLedgerInteraction() {
        CollaborationMessagingProperties disabled = new CollaborationMessagingProperties();
        CollaborationMessagingService disabledService = new CollaborationMessagingService(
            workspaceAccess,
            authorization,
            new CollaborationMessagingFeatureGate(disabled),
            repository,
            new MessagingCursorCodec("candidate-messaging-cursor-secret-32-bytes", "v1"),
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit,
            writeService,
            conversationWriteService
        );

        assertThatThrownBy(() -> disabledService.listConversations(
            PROJECT_ID,
            null,
            null,
            null,
            30
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("FEATURE_DISABLED");
            assertThat(exception.getStatus().value()).isEqualTo(404);
        });
        verifyNoInteractions(workspaceAccess, authorization, repository);
        verifyNoInteractions(audit);
    }

    @Test
    void disabledFeatureRejectsMalformedSendBeforeAuthenticationOrValidation() {
        CollaborationMessagingProperties disabled = new CollaborationMessagingProperties();
        CollaborationMessagingService disabledService = new CollaborationMessagingService(
            workspaceAccess,
            authorization,
            new CollaborationMessagingFeatureGate(disabled),
            repository,
            new MessagingCursorCodec("candidate-messaging-cursor-secret-32-bytes", "v1"),
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit,
            writeService,
            conversationWriteService
        );

        assertThatThrownBy(() -> disabledService.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            null
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("FEATURE_DISABLED");
            assertThat(exception.getStatus().value()).isEqualTo(404);
        });
        verifyNoInteractions(workspaceAccess, authorization, repository, audit);
    }

    @Test
    void enabledFeatureReturnsStable400ForMalformedSendAndAuditsOnlySafeMetadata() {
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(discussion()));

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            null
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo("COLLAB_MESSAGE_INVALID");
            assertThat(exception.getStatus().value()).isEqualTo(400);
        });

        ArgumentCaptor<ProjectAuditService.ChangeDetails> details =
            ArgumentCaptor.forClass(ProjectAuditService.ChangeDetails.class);
        verify(audit).recordIndependentOpaque(
            eq(PROJECT_ID),
            eq(7L),
            eq(ProjectAuditService.Action.MESSAGE_SEND),
            eq(ProjectAuditService.Target.COLLABORATION_CONVERSATION),
            eq(CONVERSATION_ID),
            details.capture()
        );
        assertThat(details.getValue().after()).containsEntry("result", "REJECTED")
            .containsEntry("conversationPublicId", CONVERSATION_ID)
            .containsEntry("occurredAt", NOW.toString());
        assertThat(details.getValue().after().keySet()).containsExactlyInAnyOrder(
            "conversationPublicId",
            "result",
            "occurredAt"
        );
    }

    @Test
    void sentAuditFailureFailsTheAtomicMessageTransaction() {
        Conversation conversation = discussion();
        SendMessageRequest request = new SendMessageRequest(
            "device-1:audit-failure",
            CollaborationMessageType.TEXT,
            "现场完成",
            List.of()
        );
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(conversation));
        when(repository.findIdempotentMessage(any(), any(), any(), any()))
            .thenReturn(Optional.empty());
        when(repository.countMessagesInWindow(eq(PROJECT_ID), eq(actor()), anyInt())).thenReturn(0);
        var reservation = new MessagingRepository.SequenceReservation(8L, NOW);
        when(repository.reserveNextSequence(PROJECT_ID, conversation.id())).thenReturn(reservation);
        when(publicIds.messageId()).thenReturn("msg_ffffffffffffffffffffffffffffffff");
        String digest = MessageRequestDigest.sha256(
            CollaborationMessageType.TEXT,
            request.text(),
            List.of()
        );
        StoredMessage inserted = new StoredMessage(
            72L,
            "msg_ffffffffffffffffffffffffffffffff",
            CONVERSATION_ID,
            actor(),
            request.clientMessageKey(),
            digest,
            request.text(),
            8L,
            NOW,
            List.of()
        );
        when(repository.insertMessage(
            eq(PROJECT_ID), eq(conversation), eq(actor()), any(),
            eq(request.clientMessageKey()), eq(digest), eq(request.text()),
            eq(reservation), eq(List.of())
        )).thenReturn(inserted);
        doThrow(new IllegalStateException("audit unavailable")).when(audit).recordOpaque(
            any(), any(), any(), any(), any(), any()
        );

        assertThatThrownBy(() -> service.sendMessage(PROJECT_ID, CONVERSATION_ID, null, request))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("audit unavailable");
        verify(repository).insertMessage(
            eq(PROJECT_ID), eq(conversation), eq(actor()), any(),
            eq(request.clientMessageKey()), eq(digest), eq(request.text()),
            eq(reservation), eq(List.of())
        );
    }

    @Test
    void sendPermissionRejectionIsAuditedWithoutLookingUpTheConversation() {
        doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "forbidden",
            org.springframework.http.HttpStatus.FORBIDDEN
        )).when(authorization).requireAllowed(
            7L,
            PROJECT_ID,
            "CHAT:SEND:PROJECT",
            "PROJECT"
        );

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            null
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN")
        );

        verify(repository, never()).findVisibleConversation(any(), any(), any());
        verify(audit).recordIndependentOpaque(
            eq(PROJECT_ID), eq(7L), eq(ProjectAuditService.Action.MESSAGE_SEND),
            eq(ProjectAuditService.Target.COLLABORATION_CONVERSATION),
            eq(CONVERSATION_ID),
            argThat(details ->
                "REJECTED".equals(details.after().get("result"))
                    && CONVERSATION_ID.equals(details.after().get("conversationPublicId"))
            )
        );
    }

    @Test
    void malformedConversationPathNeverBecomesAnOpaqueAuditTarget() {
        doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "forbidden",
            org.springframework.http.HttpStatus.FORBIDDEN
        )).when(authorization).requireAllowed(
            7L,
            PROJECT_ID,
            "CHAT:SEND:PROJECT",
            "PROJECT"
        );

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            "not-a-conversation",
            null,
            null
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN")
        );

        verifyNoInteractions(audit);
    }

    @Test
    void signedZeroIncrementalCursorRemainsIncremental() {
        when(repository.findProjectDiscussion(PROJECT_ID)).thenReturn(Optional.of(discussion()));
        MessagingCursorCodec codec = new MessagingCursorCodec(
            properties.getCursorSecret(),
            properties.getCursorVersion()
        );
        String after = codec.encode(new MessagingCursorCodec.Cursor(
            PROJECT_ID,
            "project-conversations",
            MEMBER_ID,
            actor().messagingEpisode(),
            MessagingCursorCodec.Direction.CONVERSATION_UPDATES,
            0L
        ));
        when(repository.listVisibleConversations(PROJECT_ID, actor(), true, 0, 0, 31))
            .thenReturn(List.of());

        service.listConversations(PROJECT_ID, null, null, after, 30);

        verify(repository).listVisibleConversations(PROJECT_ID, actor(), true, 0, 0, 31);
        verify(repository, never()).maxVisibleMessageId(any(), any());
    }

    @Test
    void conversationLastSequenceIsTheLastActorVisibleMessageOrZero() {
        when(repository.findProjectDiscussion(PROJECT_ID)).thenReturn(Optional.of(discussion()));
        Conversation globalSequenceAhead = new Conversation(
            31L,
            CONVERSATION_ID,
            Conversation.Type.PROJECT_DISCUSSION,
            99L,
            null,
            null
        );
        StoredMessage visible = new StoredMessage(
            71L,
            "msg_0123456789abcdef0123456789abcdef",
            CONVERSATION_ID,
            actor(),
            "device:visible",
            "digest",
            "当前可见",
            4L,
            NOW,
            List.of()
        );
        when(repository.listVisibleConversations(PROJECT_ID, actor(), false, 0, 0, 31))
            .thenReturn(List.of(
                new MessagingRepository.ConversationView(
                    globalSequenceAhead, null, visible, 0, 0, 71L
                ),
                new MessagingRepository.ConversationView(
                    new Conversation(
                        30L,
                        "cnv_ffffffffffffffffffffffffffffffff",
                        Conversation.Type.PROJECT_DISCUSSION,
                        8L,
                        null,
                        null
                    ),
                    null,
                    null,
                    0,
                    0,
                    0L
                )
            ));
        when(repository.maxVisibleMessageId(PROJECT_ID, actor())).thenReturn(71L);

        var response = service.listConversations(PROJECT_ID, null, null, null, 30);

        assertThat(response.items()).extracting(MessagingDtos.ConversationSummary::lastSequence)
            .containsExactly("4", "0");
    }

    @Test
    void infrastructureFailureWhileResolvingMemberIsNotHiddenAsNotFound() {
        when(repository.ensureActiveInternalMember(PROJECT_ID, 21L))
            .thenThrow(new DataAccessResourceFailureException("database offline"));

        assertThatThrownBy(() -> service.listConversations(
            PROJECT_ID,
            null,
            null,
            null,
            30
        )).isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    void sendOnlyMemberCanListDirectCandidatesButCannotMentionInMessages() {
        when(repository.listActiveInternalMembers(PROJECT_ID, actor().id(), "", 30))
            .thenReturn(List.of());

        var candidates = service.listMentionCandidates(PROJECT_ID, null, "", 30);

        assertThat(candidates.projectId()).isEqualTo(PROJECT_ID);
        verify(authorization).requireAllowed(7L, PROJECT_ID, "CHAT:SEND:PROJECT", "PROJECT");

        Conversation conversation = discussion();
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(conversation));
        doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "forbidden",
            org.springframework.http.HttpStatus.FORBIDDEN
        )).when(authorization).requireAllowed(
            7L,
            PROJECT_ID,
            "CHAT:MENTION:PROJECT",
            "PROJECT"
        );
        SendMessageRequest request = new SendMessageRequest(
            "device-1:message-mention",
            CollaborationMessageType.TEXT,
            "@李工 请确认",
            List.of("mbr_ffffffffffffffffffffffffffffffff")
        );

        assertThatThrownBy(() -> service.sendMessage(PROJECT_ID, CONVERSATION_ID, null, request))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_ACTION_FORBIDDEN")
            );
        verify(repository, never()).insertMessage(any(), any(), any(), any(), any(), any(), any(),
            any(), any());
    }

    @Test
    void equivalentWhitespaceMentionIdsAreNormalizedAndInsertedOnlyOnce() {
        Conversation conversation = discussion();
        Member target = new Member(
            22L,
            "mbr_ffffffffffffffffffffffffffffffff",
            8L,
            "李工",
            1,
            NOW.minusSeconds(60)
        );
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(conversation));
        when(repository.findActiveInternalMember(PROJECT_ID, target.publicId()))
            .thenReturn(Optional.of(target));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, target.id()))
            .thenReturn(Optional.of(target));
        when(repository.findIdempotentMessage(any(), any(), any(), any()))
            .thenReturn(Optional.empty());
        when(repository.countMessagesInWindow(eq(PROJECT_ID), eq(actor()), anyInt()))
            .thenReturn(0);
        var reservation = new MessagingRepository.SequenceReservation(8L, NOW);
        when(repository.reserveNextSequence(PROJECT_ID, conversation.id())).thenReturn(reservation);
        when(publicIds.messageId()).thenReturn("msg_ffffffffffffffffffffffffffffffff");
        String digest = MessageRequestDigest.sha256(
            CollaborationMessageType.TEXT,
            "@李工 请确认",
            List.of(target.publicId())
        );
        StoredMessage inserted = new StoredMessage(
            72L,
            "msg_ffffffffffffffffffffffffffffffff",
            CONVERSATION_ID,
            actor(),
            "device-1:message-dedup-mention",
            digest,
            "@李工 请确认",
            8,
            NOW,
            List.of(target.publicId())
        );
        when(repository.insertMessage(
            eq(PROJECT_ID),
            eq(conversation),
            eq(actor()),
            any(),
            eq("device-1:message-dedup-mention"),
            eq(digest),
            eq("@李工 请确认"),
            eq(reservation),
            eq(List.of(target))
        )).thenReturn(inserted);

        var response = service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new SendMessageRequest(
                "device-1:message-dedup-mention",
                CollaborationMessageType.TEXT,
                "@李工 请确认",
                List.of(target.publicId(), "  " + target.publicId() + " ")
            )
        );

        assertThat(response.message().mentionedMemberIds()).containsExactly(target.publicId());
        verify(repository).findActiveInternalMember(PROJECT_ID, target.publicId());
        verify(repository).findLockedActiveInternalMember(PROJECT_ID, target.id());
        verify(repository).insertMessage(
            PROJECT_ID,
            conversation,
            actor(),
            "msg_ffffffffffffffffffffffffffffffff",
            "device-1:message-dedup-mention",
            digest,
            "@李工 请确认",
            reservation,
            List.of(target)
        );
    }

    @Test
    void directConversationMayMentionOnlyItsCurrentCounterpart() {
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
            0,
            actor().id(),
            target.id()
        );
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(direct));
        when(repository.findActiveInternalMember(PROJECT_ID, target.publicId()))
            .thenReturn(Optional.of(target));
        when(repository.findActiveInternalMemberSnapshot(PROJECT_ID, target.id()))
            .thenReturn(Optional.of(target));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, target.id()))
            .thenReturn(Optional.of(target));
        when(repository.findLockedDirectConversation(
            PROJECT_ID,
            CONVERSATION_ID,
            actor().id(),
            target.id()
        )).thenReturn(Optional.of(direct));
        when(repository.lockActiveParticipantsInOrder(
            PROJECT_ID,
            direct.id(),
            List.of(actor().id(), target.id())
        )).thenReturn(List.of(
            new MessagingRepository.LockedParticipant(
                actor().id(),
                actor().messagingEpisode()
            ),
            new MessagingRepository.LockedParticipant(
                target.id(),
                target.messagingEpisode()
            )
        ));
        when(repository.findIdempotentMessage(any(), any(), any(), any()))
            .thenReturn(Optional.empty());
        when(repository.countMessagesInWindow(eq(PROJECT_ID), eq(actor()), anyInt()))
            .thenReturn(0);
        var reservation = new MessagingRepository.SequenceReservation(1L, NOW);
        when(repository.reserveNextSequence(PROJECT_ID, direct.id())).thenReturn(reservation);
        when(publicIds.messageId()).thenReturn("msg_ffffffffffffffffffffffffffffffff");
        String digest = MessageRequestDigest.sha256(
            CollaborationMessageType.TEXT,
            "@李工 请确认",
            List.of(target.publicId())
        );
        StoredMessage inserted = new StoredMessage(
            72L,
            "msg_ffffffffffffffffffffffffffffffff",
            CONVERSATION_ID,
            actor(),
            "device-1:direct-mention",
            digest,
            "@李工 请确认",
            1,
            NOW,
            List.of(target.publicId())
        );
        when(repository.insertMessage(
            PROJECT_ID,
            direct,
            actor(),
            "msg_ffffffffffffffffffffffffffffffff",
            "device-1:direct-mention",
            digest,
            "@李工 请确认",
            reservation,
            List.of(target)
        )).thenReturn(inserted);

        var response = service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new SendMessageRequest(
                "device-1:direct-mention",
                CollaborationMessageType.TEXT,
                "@李工 请确认",
                List.of(target.publicId())
            )
        );

        assertThat(response.message().mentionedMemberIds())
            .containsExactly(target.publicId());
    }

    @Test
    void directConversationRejectsMentioningAThirdProjectMember() {
        Member counterpart = new Member(
            22L,
            "mbr_eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
            8L,
            "李工",
            1,
            NOW.minusSeconds(60)
        );
        Member thirdMember = new Member(
            33L,
            "mbr_ffffffffffffffffffffffffffffffff",
            9L,
            "王工",
            1,
            NOW.minusSeconds(60)
        );
        Conversation direct = new Conversation(
            32L,
            CONVERSATION_ID,
            Conversation.Type.DIRECT,
            0,
            actor().id(),
            counterpart.id()
        );
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor()))
            .thenReturn(Optional.of(direct));
        when(repository.findActiveInternalMemberSnapshot(PROJECT_ID, counterpart.id()))
            .thenReturn(Optional.of(counterpart));

        assertThatThrownBy(() -> service.sendMessage(
            PROJECT_ID,
            CONVERSATION_ID,
            null,
            new SendMessageRequest(
                "device-1:third-member",
                CollaborationMessageType.TEXT,
                "@王工",
                List.of(thirdMember.publicId())
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_MESSAGE_MENTION_INVALID")
        );
        verify(repository, never()).insertMessage(
            any(), any(), any(), any(), any(), any(), any(), any(), any()
        );
        verify(repository, never()).findActiveInternalMember(
            PROJECT_ID,
            thirdMember.publicId()
        );
    }

    private static CollaborationMessagingProperties enabledProperties() {
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
        properties.setEnabled(true);
        properties.setCursorSecret("candidate-messaging-cursor-secret-32-bytes");
        properties.setCursorVersion("v1");
        return properties;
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

    private static Member actor() {
        return new Member(
            21L,
            MEMBER_ID,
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

    private static StoredMessage message(String digest, String body) {
        return new StoredMessage(
            71L,
            "msg_0123456789abcdef0123456789abcdef",
            CONVERSATION_ID,
            actor(),
            "device-1:message-1",
            digest,
            body,
            7,
            NOW.minusSeconds(2),
            List.of()
        );
    }
}
