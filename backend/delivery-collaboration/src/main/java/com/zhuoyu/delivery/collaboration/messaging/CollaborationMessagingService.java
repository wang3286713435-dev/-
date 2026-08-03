package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationSummary;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MemberSummary;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MentionCandidateListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MentionPage;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.Message;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MessagePage;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.UnreadSummaryResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ConversationView;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.MessageDirection;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceProjectReadAccess;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class CollaborationMessagingService {

    private static final Logger LOGGER = LoggerFactory.getLogger(CollaborationMessagingService.class);

    private static final String CHAT_VIEW = "CHAT:VIEW:PROJECT";
    private static final String CHAT_SEND = "CHAT:SEND:PROJECT";
    private static final String CHAT_MENTION = "CHAT:MENTION:PROJECT";
    private static final String PROJECT_SCOPE = "PROJECT";
    private static final String PROJECT_CURSOR_RESOURCE = "project-conversations";
    private static final String MENTION_CURSOR_RESOURCE = "project-mentions";
    private static final Pattern CLIENT_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Pattern MEMBER_PUBLIC_ID = Pattern.compile("mbr_[0-9a-f]{32}");
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_MENTIONS = 50;

    private final WorkspaceAccessService workspaceAccess;
    private final AuthorizationGateway authorization;
    private final CollaborationMessagingFeatureGate featureGate;
    private final MessagingRepository repository;
    private final MessagingCursorCodec cursorCodec;
    private final Clock clock;
    private final ProjectAuditService audit;
    private final CollaborationMessageWriteService writeService;
    private final CollaborationConversationWriteService conversationWriteService;

    public CollaborationMessagingService(
        WorkspaceAccessService workspaceAccess,
        AuthorizationGateway authorization,
        CollaborationMessagingFeatureGate featureGate,
        MessagingRepository repository,
        MessagingCursorCodec cursorCodec,
        Clock clock,
        ProjectAuditService audit,
        CollaborationMessageWriteService writeService,
        CollaborationConversationWriteService conversationWriteService
    ) {
        this.workspaceAccess = workspaceAccess;
        this.authorization = authorization;
        this.featureGate = featureGate;
        this.repository = repository;
        this.cursorCodec = cursorCodec;
        this.clock = clock;
        this.audit = audit;
        this.writeService = writeService;
        this.conversationWriteService = conversationWriteService;
    }

    public ConversationListResponse listConversations(
        Long projectId,
        String workspaceToken,
        String cursor,
        String afterCursor,
        int limit
    ) {
        return listConversations(
            projectId,
            requireReadActor(projectId, workspaceToken),
            cursor,
            afterCursor,
            limit
        );
    }

    public ConversationListResponse listConversationsWithContext(
        Long projectId,
        WorkspaceAccessContext context,
        String cursor,
        String afterCursor,
        int limit
    ) {
        return listConversations(
            projectId,
            requireReadActor(projectId, context),
            cursor,
            afterCursor,
            limit
        );
    }

    public void requireVisibleConversationWithContext(
        Long projectId,
        String conversationId,
        WorkspaceAccessContext context
    ) {
        requireConversation(projectId, conversationId, requireReadActor(projectId, context));
    }

    private ConversationListResponse listConversations(
        Long projectId,
        Actor actor,
        String cursor,
        String afterCursor,
        int limit
    ) {
        requireDiscussionInitialized(projectId, actor.archived());
        int pageSize = normalizeLimit(limit);
        if (hasText(cursor) && hasText(afterCursor)) {
            throw cursorInvalid();
        }
        long before = decodeCursor(
            cursor,
            projectId,
            PROJECT_CURSOR_RESOURCE,
            actor.member().publicId(),
            actor.member().messagingEpisode(),
            MessagingCursorCodec.Direction.CONVERSATIONS
        );
        long after = decodeCursor(
            afterCursor,
            projectId,
            PROJECT_CURSOR_RESOURCE,
            actor.member().publicId(),
            actor.member().messagingEpisode(),
            MessagingCursorCodec.Direction.CONVERSATION_UPDATES
        );
        boolean incremental = hasText(afterCursor);
        List<ConversationView> rows = actor.archived()
            ? repository.listVisibleArchivedConversations(
                projectId,
                actor.member(),
                incremental,
                before,
                after,
                pageSize + 1
            )
            : repository.listVisibleConversations(
                projectId,
                actor.member(),
                incremental,
                before,
                after,
                pageSize + 1
            );
        boolean hasMore = rows.size() > pageSize;
        if (hasMore) {
            rows = rows.subList(0, pageSize);
        }
        long next = after;
        if (incremental && !rows.isEmpty()) {
            next = rows.getLast().cursorPosition();
        } else if (!incremental) {
            next = actor.archived()
                ? repository.maxVisibleArchivedMessageId(projectId, actor.member())
                : repository.maxVisibleMessageId(projectId, actor.member());
        }
        String nextCursor = !incremental && hasMore && !rows.isEmpty()
            ? encodeCursor(
                projectId,
                PROJECT_CURSOR_RESOURCE,
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.CONVERSATIONS,
                rows.getLast().conversation().id()
            )
            : null;
        return new ConversationListResponse(
            projectId,
            rows.stream().map(this::toConversation).toList(),
            nextCursor,
            encodeCursor(
                projectId,
                PROJECT_CURSOR_RESOURCE,
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.CONVERSATION_UPDATES,
                next
            ),
            hasMore
        );
    }

    public DirectConversationResponse openDirectConversation(
        Long projectId,
        String workspaceToken,
        DirectConversationRequest request
    ) {
        return openDirectConversation(
            projectId,
            requireActor(projectId, workspaceToken, CHAT_SEND),
            request
        );
    }

    public DirectConversationResponse openDirectConversationWithContext(
        Long projectId,
        WorkspaceAccessContext context,
        DirectConversationRequest request
    ) {
        return openDirectConversation(
            projectId,
            requireActor(projectId, context, CHAT_SEND),
            request
        );
    }

    private DirectConversationResponse openDirectConversation(
        Long projectId,
        Actor actor,
        DirectConversationRequest request
    ) {
        String targetPublicId = requiredText(request == null ? null : request.memberId());
        if (actor.member().publicId().equals(targetPublicId)) {
            throw error(
                "COLLAB_DIRECT_SELF_NOT_ALLOWED",
                "不能与自己创建一对一对话",
                HttpStatus.BAD_REQUEST
            );
        }
        Member target = repository.findActiveInternalMemberSnapshot(projectId, targetPublicId)
            .orElseThrow(CollaborationMessagingService::memberNotFound);
        var result = conversationWriteService.openDirect(
            new CollaborationConversationWriteService.OpenDirectCommand(
                projectId,
                actor.context(),
                actor.member(),
                target
            )
        );
        return new DirectConversationResponse(projectId, toConversation(result.view()));
    }

    public UnreadSummaryResponse getUnreadSummary(
        Long projectId,
        String workspaceToken
    ) {
        return getUnreadSummary(projectId, requireReadActor(projectId, workspaceToken));
    }

    public UnreadSummaryResponse getUnreadSummaryWithContext(
        Long projectId,
        WorkspaceAccessContext context
    ) {
        return getUnreadSummary(projectId, requireReadActor(projectId, context));
    }

    private UnreadSummaryResponse getUnreadSummary(Long projectId, Actor actor) {
        requireDiscussionInitialized(projectId, actor.archived());
        MessagingRepository.UnreadSummary summary = actor.archived()
            ? repository.countArchivedUnreadSummary(projectId, actor.member())
            : repository.countUnreadSummary(projectId, actor.member());
        return new UnreadSummaryResponse(
            projectId,
            summary.unreadCount(),
            summary.mentionCount()
        );
    }

    public MessagePage listMessages(
        Long projectId,
        String conversationId,
        String workspaceToken,
        String beforeCursor,
        String afterCursor,
        int limit
    ) {
        return listMessages(
            projectId,
            conversationId,
            requireReadActor(projectId, workspaceToken),
            beforeCursor,
            afterCursor,
            limit
        );
    }

    public MessagePage listMessagesWithContext(
        Long projectId,
        String conversationId,
        WorkspaceAccessContext context,
        String beforeCursor,
        String afterCursor,
        int limit
    ) {
        return listMessages(
            projectId,
            conversationId,
            requireReadActor(projectId, context),
            beforeCursor,
            afterCursor,
            limit
        );
    }

    private MessagePage listMessages(
        Long projectId,
        String conversationId,
        Actor actor,
        String beforeCursor,
        String afterCursor,
        int limit
    ) {
        Conversation conversation = requireConversation(projectId, conversationId, actor);
        if (hasText(beforeCursor) && hasText(afterCursor)) {
            throw cursorInvalid();
        }
        int pageSize = normalizeLimit(limit);
        MessageDirection direction = MessageDirection.LATEST;
        Long position = null;
        if (hasText(beforeCursor)) {
            direction = MessageDirection.BEFORE;
            position = cursorCodec.decode(
                beforeCursor,
                projectId,
                conversation.publicId(),
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.BEFORE
            ).sequence();
        } else if (hasText(afterCursor)) {
            direction = MessageDirection.AFTER;
            position = cursorCodec.decode(
                afterCursor,
                projectId,
                conversation.publicId(),
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.AFTER
            ).sequence();
        }
        List<StoredMessage> rows = new ArrayList<>(repository.listMessages(
            projectId,
            conversation,
            actor.member(),
            direction,
            position,
            pageSize + 1
        ));
        boolean hasMore = rows.size() > pageSize;
        if (hasMore) {
            if (direction == MessageDirection.AFTER) {
                rows = new ArrayList<>(rows.subList(0, pageSize));
            } else {
                rows = new ArrayList<>(rows.subList(rows.size() - pageSize, rows.size()));
            }
        }
        long first = rows.isEmpty() ? 0L : rows.getFirst().sequence();
        long last = rows.isEmpty()
            ? (position == null ? 0L : position)
            : rows.getLast().sequence();
        boolean hasOlder = !rows.isEmpty()
            && repository.hasMessageBefore(projectId, conversation, actor.member(), first);
        boolean moreAfter = direction == MessageDirection.AFTER && hasMore;
        return new MessagePage(
            projectId,
            conversation.publicId(),
            rows.stream().map(this::toMessage).toList(),
            hasOlder ? encodeCursor(
                projectId,
                conversation.publicId(),
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.BEFORE,
                first
            ) : null,
            encodeCursor(
                projectId,
                conversation.publicId(),
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.AFTER,
                last
            ),
            hasOlder,
            moreAfter
        );
    }

    public SendMessageResponse sendMessage(
        Long projectId,
        String conversationId,
        String workspaceToken,
        SendMessageRequest request
    ) {
        featureGate.requireEnabled();
        WorkspaceAccessContext context = workspaceAccess.requireProjectAccess(projectId, workspaceToken);
        return sendMessage(projectId, conversationId, requireSendActor(context, conversationId), request);
    }

    public SendMessageResponse sendMessageWithContext(
        Long projectId,
        String conversationId,
        WorkspaceAccessContext context,
        SendMessageRequest request
    ) {
        featureGate.requireEnabled();
        requireExactContext(projectId, context);
        return sendMessage(projectId, conversationId, requireSendActor(context, conversationId), request);
    }

    private Actor requireSendActor(
        WorkspaceAccessContext context,
        String conversationId
    ) {
        try {
            requireCentralPermission(context, CHAT_SEND);
        } catch (BusinessException exception) {
            auditSendBestEffort(context, conversationId, null, "REJECTED");
            throw exception;
        }
        Actor actor;
        try {
            actor = requireEnabledInternalActor(context);
        } catch (BusinessException exception) {
            auditSendBestEffort(context, conversationId, null, "REJECTED");
            throw exception;
        }
        return actor;
    }

    private SendMessageResponse sendMessage(
        Long projectId,
        String conversationId,
        Actor actor,
        SendMessageRequest request
    ) {
        Conversation conversation = null;
        boolean currentActorDirect = MessagingAuditDetails.isConversationPublicId(
            conversationId
        ) && repository.isCurrentActorDirectConversation(
            projectId,
            conversationId.trim(),
            actor.member()
        );
        try {
            conversation = requireConversation(projectId, conversationId, actor.member());
            CollaborationMessageWriteService.DirectParticipantSnapshot directParticipants =
                directParticipantSnapshot(projectId, conversation, actor.member());
            ValidatedMessage validated = validateMessage(
                request,
                conversation,
                actor,
                directParticipants
            );
            String digest = MessageRequestDigest.sha256(
                validated.type(),
                validated.text(),
                validated.mentionPublicIds()
            );
            CollaborationMessageWriteService.Result result = writeService.execute(
                new CollaborationMessageWriteService.Command(
                    projectId,
                    actor.context(),
                    actor.member(),
                    conversation.publicId(),
                    validated.clientMessageKey(),
                    digest,
                    validated.text(),
                    validated.mentions(),
                    directParticipants
                )
            );
            conversation = result.conversation();
            if (result.deduplicated()) {
                auditSendBestEffort(actor.context(), conversation.publicId(),
                    result.message(), "DEDUPLICATED");
                return sendResponse(
                    projectId,
                    conversation,
                    validated.clientMessageKey(),
                    true,
                    result.message()
                );
            }
            return sendResponse(
                projectId,
                conversation,
                validated.clientMessageKey(),
                false,
                result.message()
            );
        } catch (MessagingRateLimitException exception) {
            auditSendBestEffort(actor.context(), conversationId, null, "RATE_LIMITED");
            throw exception;
        } catch (BusinessException exception) {
            String result = "COLLAB_MESSAGE_IDEMPOTENCY_CONFLICT".equals(exception.getCode())
                ? "IDEMPOTENCY_CONFLICT"
                : "REJECTED";
            if (!isDirectConversationUnavailable(
                conversation,
                currentActorDirect,
                exception
            )) {
                auditSendBestEffort(actor.context(), conversationId, null, result);
            }
            throw exception;
        }
    }

    private static boolean isDirectConversationUnavailable(
        Conversation conversation,
        boolean currentActorDirect,
        BusinessException exception
    ) {
        return (currentActorDirect
            || (conversation != null && conversation.type() == Conversation.Type.DIRECT))
            && "COLLAB_CONVERSATION_NOT_FOUND".equals(exception.getCode());
    }

    private void auditSendBestEffort(
        WorkspaceAccessContext context,
        String conversationPublicId,
        StoredMessage message,
        String result
    ) {
        if (message == null
            && !MessagingAuditDetails.isConversationPublicId(conversationPublicId)) {
            return;
        }
        try {
            String targetId = message == null
                ? conversationPublicId
                : message.publicId();
            ProjectAuditService.Target target = message == null
                ? ProjectAuditService.Target.COLLABORATION_CONVERSATION
                : ProjectAuditService.Target.COLLABORATION_MESSAGE;
            audit.recordIndependentOpaque(
                context.projectId(),
                context.userId(),
                ProjectAuditService.Action.MESSAGE_SEND,
                target,
                targetId,
                auditDetails(conversationPublicId, message, result)
            );
        } catch (RuntimeException exception) {
            LOGGER.warn(
                "Collaboration message audit failed projectId={} actorUserId={} result={}",
                context.projectId(),
                context.userId(),
                result
            );
        }
    }

    private ProjectAuditService.ChangeDetails auditDetails(
        String conversationPublicId,
        StoredMessage message,
        String result
    ) {
        return MessagingAuditDetails.send(
            clock,
            conversationPublicId,
            message,
            result
        );
    }

    public ReadPositionResponse updateReadPosition(
        Long projectId,
        String conversationId,
        String workspaceToken,
        ReadPositionRequest request
    ) {
        return updateReadPosition(
            projectId,
            conversationId,
            requireActor(projectId, workspaceToken, CHAT_VIEW),
            request
        );
    }

    public ReadPositionResponse updateReadPositionWithContext(
        Long projectId,
        String conversationId,
        WorkspaceAccessContext context,
        ReadPositionRequest request
    ) {
        return updateReadPosition(
            projectId,
            conversationId,
            requireActor(projectId, context, CHAT_VIEW),
            request
        );
    }

    private ReadPositionResponse updateReadPosition(
        Long projectId,
        String conversationId,
        Actor actor,
        ReadPositionRequest request
    ) {
        String messageId = requiredText(request == null ? null : request.lastReadMessageId());
        var result = conversationWriteService.advanceReadPosition(
            new CollaborationConversationWriteService.AdvanceReadCommand(
                projectId,
                actor.context(),
                actor.member(),
                conversationId,
                messageId,
                clock.instant()
            )
        );
        var position = result.position();
        return new ReadPositionResponse(
            projectId,
            result.conversation().publicId(),
            position.message().publicId(),
            Long.toString(position.lastReadSequence()),
            position.readAt()
        );
    }

    public MentionPage listMentions(
        Long projectId,
        String workspaceToken,
        String beforeCursor,
        String afterCursor,
        int limit
    ) {
        return listMentions(
            projectId,
            requireReadActor(projectId, workspaceToken),
            beforeCursor,
            afterCursor,
            limit
        );
    }

    public MentionPage listMentionsWithContext(
        Long projectId,
        WorkspaceAccessContext context,
        String beforeCursor,
        String afterCursor,
        int limit
    ) {
        return listMentions(
            projectId,
            requireReadActor(projectId, context),
            beforeCursor,
            afterCursor,
            limit
        );
    }

    private MentionPage listMentions(
        Long projectId,
        Actor actor,
        String beforeCursor,
        String afterCursor,
        int limit
    ) {
        if (hasText(beforeCursor) && hasText(afterCursor)) {
            throw cursorInvalid();
        }
        int pageSize = normalizeLimit(limit);
        MessageDirection direction = MessageDirection.LATEST;
        Long position = null;
        if (hasText(beforeCursor)) {
            direction = MessageDirection.BEFORE;
            position = decodeCursor(
                beforeCursor,
                projectId,
                MENTION_CURSOR_RESOURCE,
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.MENTIONS_BEFORE
            );
        } else if (hasText(afterCursor)) {
            direction = MessageDirection.AFTER;
            position = decodeCursor(
                afterCursor,
                projectId,
                MENTION_CURSOR_RESOURCE,
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.MENTIONS_AFTER
            );
        }
        var rows = new ArrayList<>(repository.listMentions(
            projectId,
            actor.member(),
            direction,
            position,
            pageSize + 1
        ));
        boolean overflow = rows.size() > pageSize;
        if (overflow) {
            if (direction == MessageDirection.AFTER) {
                rows = new ArrayList<>(rows.subList(0, pageSize));
            } else {
                rows = new ArrayList<>(rows.subList(rows.size() - pageSize, rows.size()));
            }
        }
        boolean hasOlder = direction != MessageDirection.AFTER && overflow;
        boolean hasMore = direction == MessageDirection.AFTER && overflow;
        long first = rows.isEmpty() ? 0L : rows.getFirst().cursorPosition();
        long last = rows.isEmpty() ? (position == null ? 0L : position) : rows.getLast().cursorPosition();
        return new MentionPage(
            projectId,
            rows.stream().map(row -> toMessage(row.message())).toList(),
            hasOlder ? encodeCursor(
                projectId,
                MENTION_CURSOR_RESOURCE,
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.MENTIONS_BEFORE,
                first
            ) : null,
            encodeCursor(
                projectId,
                MENTION_CURSOR_RESOURCE,
                actor.member().publicId(),
                actor.member().messagingEpisode(),
                MessagingCursorCodec.Direction.MENTIONS_AFTER,
                last
            ),
            hasOlder,
            hasMore
        );
    }

    public MentionCandidateListResponse listMentionCandidates(
        Long projectId,
        String workspaceToken,
        String query,
        int limit
    ) {
        return listMentionCandidates(
            projectId,
            requireActorWithAnyPermission(
                projectId,
                workspaceToken,
                CHAT_SEND,
                CHAT_MENTION
            ),
            query,
            limit
        );
    }

    public MentionCandidateListResponse listMentionCandidatesWithContext(
        Long projectId,
        WorkspaceAccessContext context,
        String query,
        int limit
    ) {
        return listMentionCandidates(
            projectId,
            requireActorWithAnyPermission(
                projectId,
                context,
                CHAT_SEND,
                CHAT_MENTION
            ),
            query,
            limit
        );
    }

    private MentionCandidateListResponse listMentionCandidates(
        Long projectId,
        Actor actor,
        String query,
        int limit
    ) {
        String normalized = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > 100) {
            throw messageInvalid("搜索关键词过长");
        }
        int pageSize = normalizeLimit(limit);
        List<MemberSummary> members = repository.listActiveInternalMembers(
            projectId,
            actor.member().id(),
            normalized,
            pageSize
        )
            .stream()
            .map(this::toMember)
            .toList();
        return new MentionCandidateListResponse(projectId, members);
    }

    private Actor requireActor(Long projectId, String workspaceToken, String permission) {
        featureGate.requireEnabled();
        WorkspaceAccessContext context = workspaceAccess.requireProjectAccess(projectId, workspaceToken);
        requireCentralPermission(context, permission);
        return requireEnabledInternalActor(context);
    }

    private Actor requireActor(
        Long projectId,
        WorkspaceAccessContext context,
        String permission
    ) {
        featureGate.requireEnabled();
        requireExactContext(projectId, context);
        requireCentralPermission(context, permission);
        return requireEnabledInternalActor(context);
    }

    private Actor requireReadActor(Long projectId, String workspaceToken) {
        featureGate.requireEnabled();
        WorkspaceProjectReadAccess readAccess = workspaceAccess.requireProjectReadAccess(
            projectId,
            workspaceToken
        );
        if (!readAccess.archived()) {
            requireCentralPermission(readAccess.context(), CHAT_VIEW);
            return requireEnabledInternalActor(readAccess.context());
        }
        WorkspaceAccessContext context = readAccess.context();
        if (context.memberType()
            != com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType.INTERNAL) {
            throw conversationNotFound();
        }
        Member member = repository.findArchivedInternalMember(
            context.projectId(),
            context.memberId()
        ).orElseThrow(CollaborationMessagingService::conversationNotFound);
        return new Actor(context, member, true);
    }

    private Actor requireReadActor(Long projectId, WorkspaceAccessContext context) {
        return requireActor(projectId, context, CHAT_VIEW);
    }

    private Actor requireActorWithAnyPermission(
        Long projectId,
        String workspaceToken,
        String firstPermission,
        String secondPermission
    ) {
        featureGate.requireEnabled();
        WorkspaceAccessContext context = workspaceAccess.requireProjectAccess(projectId, workspaceToken);
        try {
            authorization.requireAllowed(
                context.userId(),
                context.projectId(),
                firstPermission,
                PROJECT_SCOPE
            );
        } catch (BusinessException firstFailure) {
            requireCentralPermission(context, secondPermission);
        }
        return requireEnabledInternalActor(context);
    }

    private Actor requireActorWithAnyPermission(
        Long projectId,
        WorkspaceAccessContext context,
        String firstPermission,
        String secondPermission
    ) {
        featureGate.requireEnabled();
        requireExactContext(projectId, context);
        try {
            authorization.requireAllowed(
                context.userId(),
                context.projectId(),
                firstPermission,
                PROJECT_SCOPE
            );
        } catch (BusinessException firstFailure) {
            requireCentralPermission(context, secondPermission);
        }
        return requireEnabledInternalActor(context);
    }

    private static void requireExactContext(
        Long projectId,
        WorkspaceAccessContext context
    ) {
        if (context == null
            || projectId == null
            || !Objects.equals(projectId, context.projectId())
            || context.userId() == null
            || context.memberId() == null) {
            throw conversationNotFound();
        }
    }

    private Actor requireEnabledInternalActor(WorkspaceAccessContext context) {
        if (context.memberType() != com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType.INTERNAL) {
            throw conversationNotFound();
        }
        Member member;
        try {
            member = repository.ensureActiveInternalMember(context.projectId(), context.memberId());
        } catch (MessagingMemberUnavailableException exception) {
            throw conversationNotFound();
        }
        if (!Objects.equals(member.userId(), context.userId())) {
            throw conversationNotFound();
        }
        return new Actor(context, member, false);
    }

    private void requireCentralPermission(WorkspaceAccessContext context, String permission) {
        try {
            authorization.requireAllowed(
                context.userId(),
                context.projectId(),
                permission,
                PROJECT_SCOPE
            );
        } catch (BusinessException exception) {
            throw error(
                "COLLAB_ACTION_FORBIDDEN",
                "当前项目角色无权执行此操作",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private void requireDiscussionInitialized(Long projectId, boolean archived) {
        boolean missing = archived
            ? repository.findArchivedProjectDiscussion(projectId).isEmpty()
            : repository.findProjectDiscussion(projectId).isEmpty();
        if (missing) {
            throw error(
                "COLLAB_PROJECT_DISCUSSION_NOT_INITIALIZED",
                "项目讨论区尚未初始化，请重新进入项目",
                HttpStatus.CONFLICT
            );
        }
    }

    private Conversation requireConversation(Long projectId, String conversationId, Member actor) {
        return requireConversation(projectId, conversationId, actor, false);
    }

    private Conversation requireConversation(Long projectId, String conversationId, Actor actor) {
        return requireConversation(
            projectId,
            conversationId,
            actor.member(),
            actor.archived()
        );
    }

    private Conversation requireConversation(
        Long projectId,
        String conversationId,
        Member actor,
        boolean archived
    ) {
        if (!hasText(conversationId)) {
            throw conversationNotFound();
        }
        Optional<Conversation> visible = archived
            ? repository.findVisibleArchivedConversation(projectId, conversationId.trim(), actor)
            : repository.findVisibleConversation(projectId, conversationId.trim(), actor);
        return visible
            .orElseThrow(CollaborationMessagingService::conversationNotFound);
    }

    private ValidatedMessage validateMessage(
        SendMessageRequest request,
        Conversation conversation,
        Actor actor,
        CollaborationMessageWriteService.DirectParticipantSnapshot directParticipants
    ) {
        if (request == null
            || request.type() != CollaborationMessageType.TEXT
            || request.text() == null
            || request.text().isBlank()
            || request.text().codePointCount(0, request.text().length()) > 4000
            || !CLIENT_KEY.matcher(Objects.toString(request.clientMessageKey(), "")).matches()) {
            throw messageInvalid("消息内容或幂等编号无效");
        }
        LinkedHashSet<String> normalizedMentionIds = new LinkedHashSet<>();
        if (request.mentionedMemberIds() != null) {
            for (String rawMentionId : request.mentionedMemberIds()) {
                if (rawMentionId == null) {
                    throw mentionInvalid();
                }
                String normalizedMentionId = rawMentionId.trim();
                if (!MEMBER_PUBLIC_ID.matcher(normalizedMentionId).matches()) {
                    throw mentionInvalid();
                }
                normalizedMentionIds.add(normalizedMentionId);
            }
        }
        List<String> mentionIds = List.copyOf(normalizedMentionIds);
        if (mentionIds.size() > MAX_MENTIONS
            || mentionIds.stream().anyMatch(value -> !hasText(value))) {
            throw mentionInvalid();
        }
        List<Member> mentions = new ArrayList<>();
        if (!mentionIds.isEmpty()) {
            requireCentralPermission(actor.context(), CHAT_MENTION);
            if (conversation.type() == Conversation.Type.DIRECT) {
                if (directParticipants == null
                    || mentionIds.size() != 1
                    || !Objects.equals(
                        mentionIds.getFirst(),
                        directParticipants.target().publicId()
                    )) {
                    throw mentionInvalid();
                }
                mentions.add(directParticipants.target());
            } else {
                for (String publicId : mentionIds) {
                    Member member = repository.findActiveInternalMember(
                        actor.context().projectId(),
                        publicId
                    ).orElseThrow(CollaborationMessagingService::mentionInvalid);
                    if (member.id().equals(actor.member().id())) {
                        throw mentionInvalid();
                    }
                    mentions.add(member);
                }
            }
        }
        List<String> sorted = mentions.stream().map(Member::publicId).sorted().toList();
        return new ValidatedMessage(
            request.clientMessageKey(),
            request.type(),
            request.text(),
            List.copyOf(mentions),
            sorted
        );
    }

    private CollaborationMessageWriteService.DirectParticipantSnapshot directParticipantSnapshot(
        Long projectId,
        Conversation conversation,
        Member actor
    ) {
        if (conversation.type() != Conversation.Type.DIRECT) {
            return null;
        }
        Long lowMemberId = conversation.directMemberLowId();
        Long highMemberId = conversation.directMemberHighId();
        if (lowMemberId == null
            || highMemberId == null
            || lowMemberId >= highMemberId
            || (!Objects.equals(actor.id(), lowMemberId)
                && !Objects.equals(actor.id(), highMemberId))) {
            throw conversationNotFound();
        }
        Long targetMemberId = Objects.equals(actor.id(), lowMemberId)
            ? highMemberId
            : lowMemberId;
        Member target = repository.findActiveInternalMemberSnapshot(projectId, targetMemberId)
            .orElseThrow(CollaborationMessagingService::conversationNotFound);
        return new CollaborationMessageWriteService.DirectParticipantSnapshot(
            target,
            lowMemberId,
            highMemberId
        );
    }

    private SendMessageResponse sendResponse(
        Long projectId,
        Conversation conversation,
        String clientMessageKey,
        boolean deduplicated,
        StoredMessage message
    ) {
        return new SendMessageResponse(
            projectId,
            conversation.publicId(),
            clientMessageKey,
            deduplicated,
            toMessage(message)
        );
    }

    private ConversationSummary toConversation(ConversationView view) {
        String title = view.conversation().type() == Conversation.Type.PROJECT_DISCUSSION
            ? "项目讨论"
            : view.counterpart() == null ? "一对一对话" : view.counterpart().displayName();
        return new ConversationSummary(
            view.conversation().publicId(),
            CollaborationConversationType.valueOf(view.conversation().type().name()),
            title,
            view.counterpart() == null ? null : toMember(view.counterpart()),
            view.lastMessage() == null ? null : toMessage(view.lastMessage()),
            view.unreadCount(),
            view.mentionCount(),
            Long.toString(view.lastMessage() == null ? 0L : view.lastMessage().sequence())
        );
    }

    private Message toMessage(StoredMessage message) {
        return new Message(
            message.publicId(),
            message.conversationPublicId(),
            toMember(message.sender()),
            CollaborationMessageType.TEXT,
            message.body(),
            Long.toString(message.sequence()),
            message.mentionedMemberPublicIds(),
            message.createdAt()
        );
    }

    private MemberSummary toMember(Member member) {
        return new MemberSummary(member.publicId(), member.displayName());
    }

    private long decodeCursor(
        String raw,
        Long projectId,
        String resource,
        String memberId,
        long memberEpisode,
        MessagingCursorCodec.Direction direction
    ) {
        if (!hasText(raw)) {
            return 0L;
        }
        return cursorCodec.decode(
            raw,
            projectId,
            resource,
            memberId,
            memberEpisode,
            direction
        ).sequence();
    }

    private String encodeCursor(
        Long projectId,
        String resource,
        String memberId,
        long memberEpisode,
        MessagingCursorCodec.Direction direction,
        long position
    ) {
        return cursorCodec.encode(new MessagingCursorCodec.Cursor(
            projectId,
            resource,
            memberId,
            memberEpisode,
            direction,
            position
        ));
    }

    private static int normalizeLimit(int limit) {
        if (limit <= 0) {
            return 30;
        }
        return Math.min(limit, MAX_PAGE_SIZE);
    }

    private static String requiredText(String value) {
        if (!hasText(value)) {
            throw messageInvalid("请求内容不能为空");
        }
        return value.trim();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static BusinessException conversationNotFound() {
        return error(
            "COLLAB_CONVERSATION_NOT_FOUND",
            "目标对话不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException memberNotFound() {
        return error(
            "COLLAB_MEMBER_NOT_FOUND",
            "目标员工不存在或已不可联系",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException messageInvalid(String message) {
        return error("COLLAB_MESSAGE_INVALID", message, HttpStatus.BAD_REQUEST);
    }

    private static BusinessException mentionInvalid() {
        return error(
            "COLLAB_MESSAGE_MENTION_INVALID",
            "提及成员无效或不属于当前项目",
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException cursorInvalid() {
        return error(
            "COLLAB_MESSAGE_CURSOR_INVALID",
            "消息游标无效或已不属于当前对话",
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException error(String code, String message, HttpStatus status) {
        return new BusinessException(code, message, status);
    }

    private record Actor(
        WorkspaceAccessContext context,
        Member member,
        boolean archived
    ) {
    }

    private record ValidatedMessage(
        String clientMessageKey,
        CollaborationMessageType type,
        String text,
        List<Member> mentions,
        List<String> mentionPublicIds
    ) {
    }

}
