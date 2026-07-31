package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.SequenceReservation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns the one transaction that publishes a message and its mandatory SENT audit event.
 * The public orchestration service deliberately invokes this bean without holding a transaction.
 */
@Service
public class CollaborationMessageWriteService {

    private static final String CHAT_SEND = "CHAT:SEND:PROJECT";
    private static final String CHAT_MENTION = "CHAT:MENTION:PROJECT";

    private final CollaborationMessagingProperties properties;
    private final MessagingRepository repository;
    private final MessagingPublicIdGenerator publicIds;
    private final Clock clock;
    private final ProjectAuditService audit;
    private final ProjectAuthorizationApplicationService authorization;
    private final MessageNotificationOutboxPort notifications;

    public CollaborationMessageWriteService(
        CollaborationMessagingProperties properties,
        MessagingRepository repository,
        MessagingPublicIdGenerator publicIds,
        Clock clock,
        ProjectAuditService audit,
        ProjectAuthorizationApplicationService authorization
    ) {
        this(
            properties,
            repository,
            publicIds,
            clock,
            audit,
            authorization,
            MessageNotificationOutboxPort.noop()
        );
    }

    @Autowired
    public CollaborationMessageWriteService(
        CollaborationMessagingProperties properties,
        MessagingRepository repository,
        MessagingPublicIdGenerator publicIds,
        Clock clock,
        ProjectAuditService audit,
        ProjectAuthorizationApplicationService authorization,
        MessageNotificationOutboxPort notifications
    ) {
        this.properties = properties;
        this.repository = repository;
        this.publicIds = publicIds;
        this.clock = clock;
        this.audit = audit;
        this.authorization = authorization;
        this.notifications = notifications;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result execute(Command command) {
        Member currentSender = MessagingWriteAccessGuard.lockAndRequire(
            repository,
            authorization,
            command.projectId(),
            command.context(),
            command.sender(),
            command.mentions(),
            CHAT_SEND
        );
        if (!command.mentions().isEmpty()) {
            MessagingWriteAccessGuard.requirePermission(
                authorization,
                command.context(),
                command.projectId(),
                CHAT_MENTION
            );
        }
        Conversation conversation = repository.findVisibleConversation(
            command.projectId(),
            command.conversationPublicId(),
            currentSender
        ).orElseThrow(CollaborationMessageWriteService::conversationNotFound);
        StoredMessage existing = repository.findIdempotentMessage(
            command.projectId(),
            conversation.id(),
            currentSender,
            command.clientMessageKey()
        ).orElse(null);
        if (existing != null) {
            if (!existing.requestDigest().equals(command.requestDigest())) {
                throw idempotencyConflict();
            }
            return new Result(conversation, existing, true);
        }

        enforceRateLimit(command.projectId(), currentSender);
        List<Member> currentMentions = requireCurrentMentions(command, currentSender);
        SequenceReservation reservation = repository.reserveNextSequence(
            command.projectId(),
            conversation.id()
        );
        StoredMessage created = repository.insertMessage(
            command.projectId(),
            conversation,
            currentSender,
            publicIds.messageId(),
            command.clientMessageKey(),
            command.requestDigest(),
            command.body(),
            reservation,
            currentMentions
        );
        audit.recordOpaque(
            command.context().projectId(),
            command.context().userId(),
            ProjectAuditService.Action.MESSAGE_SEND,
            ProjectAuditService.Target.COLLABORATION_MESSAGE,
            created.publicId(),
            MessagingAuditDetails.send(
                clock,
                conversation.publicId(),
                created,
                "SENT"
            )
        );
        notifications.register(
            command.projectId(),
            conversation,
            currentSender,
            created,
            currentMentions
        );
        return new Result(conversation, created, false);
    }

    private List<Member> requireCurrentMentions(Command command, Member sender) {
        if (command.mentions().isEmpty()) {
            return List.of();
        }
        List<Member> current = new ArrayList<>(command.mentions().size());
        for (Member requested : command.mentions()) {
            Member member = repository.findLockedActiveInternalMember(
                command.projectId(),
                requested.id()
            ).orElseThrow(CollaborationMessageWriteService::mentionInvalid);
            if (member.id().equals(sender.id())) {
                throw mentionInvalid();
            }
            if (!Objects.equals(member.id(), requested.id())
                || !Objects.equals(member.userId(), requested.userId())
                || member.messagingEpisode() != requested.messagingEpisode()) {
                throw mentionInvalid();
            }
            current.add(member);
        }
        return List.copyOf(current);
    }

    private void enforceRateLimit(Long projectId, Member sender) {
        if (repository.countMessagesInWindow(projectId, sender, 10)
            >= Math.max(1, properties.getMessagesPerTenSeconds())) {
            throw new MessagingRateLimitException(10);
        }
        if (repository.countMessagesInWindow(projectId, sender, 60)
            >= Math.max(1, properties.getMessagesPerMinute())) {
            throw new MessagingRateLimitException(60);
        }
    }

    private static BusinessException conversationNotFound() {
        return new BusinessException(
            "COLLAB_CONVERSATION_NOT_FOUND",
            "目标对话不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException mentionInvalid() {
        return new BusinessException(
            "COLLAB_MESSAGE_MENTION_INVALID",
            "提及成员无效或不属于当前项目",
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException idempotencyConflict() {
        return new BusinessException(
            "COLLAB_MESSAGE_IDEMPOTENCY_CONFLICT",
            "相同消息编号已用于不同内容",
            HttpStatus.CONFLICT
        );
    }

    public record Command(
        Long projectId,
        WorkspaceAccessContext context,
        Member sender,
        String conversationPublicId,
        String clientMessageKey,
        String requestDigest,
        String body,
        List<Member> mentions
    ) {
        public Command {
            mentions = List.copyOf(mentions);
        }
    }

    public record Result(
        Conversation conversation,
        StoredMessage message,
        boolean deduplicated
    ) {
    }
}
