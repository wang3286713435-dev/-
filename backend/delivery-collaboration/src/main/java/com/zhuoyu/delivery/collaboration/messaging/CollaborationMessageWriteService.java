package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedParticipant;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.SequenceReservation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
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

    private final CollaborationMessagingProperties properties;
    private final MessagingRepository repository;
    private final MessagingPublicIdGenerator publicIds;
    private final Clock clock;
    private final ProjectAuditService audit;
    private final ProjectAuthorizationApplicationService authorization;
    private final ProjectSpaceRepository projectSpaces;
    private final CoreProjectMembershipSource coreMemberships;
    private final MessageNotificationOutboxPort notifications;

    CollaborationMessageWriteService(
        CollaborationMessagingProperties properties,
        MessagingRepository repository,
        MessagingPublicIdGenerator publicIds,
        Clock clock,
        ProjectAuditService audit,
        ProjectAuthorizationApplicationService authorization,
        ProjectSpaceRepository projectSpaces,
        CoreProjectMembershipSource coreMemberships
    ) {
        this(
            properties,
            repository,
            publicIds,
            clock,
            audit,
            authorization,
            projectSpaces,
            coreMemberships,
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
        ProjectSpaceRepository projectSpaces,
        CoreProjectMembershipSource coreMemberships,
        MessageNotificationOutboxPort notifications
    ) {
        this.properties = properties;
        this.repository = repository;
        this.publicIds = publicIds;
        this.clock = clock;
        this.audit = audit;
        this.authorization = authorization;
        this.projectSpaces = projectSpaces;
        this.coreMemberships = coreMemberships;
        this.notifications = notifications;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result execute(Command command) {
        Member currentSender;
        List<Member> currentMentions;
        Conversation conversation;
        if (command.directParticipants() != null) {
            DirectParticipantSnapshot direct = command.directParticipants();
            MessagingWriteAccessGuard.DirectMembers current =
                MessagingWriteAccessGuard.lockDirectSendAndRequire(
                    repository,
                    authorization,
                    projectSpaces,
                    coreMemberships,
                    command.projectId(),
                    command.context(),
                    command.sender(),
                    direct.target(),
                    command.mentions()
                );
            currentSender = current.actor();
            List<Long> directMemberIds = List.of(
                Math.min(currentSender.id(), current.target().id()),
                Math.max(currentSender.id(), current.target().id())
            );
            if (!Objects.equals(direct.lowMemberId(), directMemberIds.get(0))
                || !Objects.equals(direct.highMemberId(), directMemberIds.get(1))) {
                throw conversationNotFound();
            }
            conversation = repository.findLockedDirectConversation(
                command.projectId(),
                command.conversationPublicId(),
                direct.lowMemberId(),
                direct.highMemberId()
            ).orElseThrow(CollaborationMessageWriteService::conversationNotFound);
            requireCurrentDirectParticipants(
                command.projectId(),
                conversation,
                currentSender,
                current.target(),
                directMemberIds
            );
            currentMentions = command.mentions().isEmpty()
                ? List.of()
                : List.of(current.target());
        } else {
            MessagingWriteAccessGuard.MessageMembers current =
                MessagingWriteAccessGuard.lockDiscussionSendAndRequire(
                repository,
                authorization,
                projectSpaces,
                coreMemberships,
                command.projectId(),
                command.context(),
                command.sender(),
                command.mentions()
            );
            currentSender = current.actor();
            currentMentions = current.mentions();
            conversation = repository.findVisibleConversation(
                command.projectId(),
                command.conversationPublicId(),
                currentSender
            ).orElseThrow(CollaborationMessageWriteService::conversationNotFound);
        }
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

    private void requireCurrentDirectParticipants(
        Long projectId,
        Conversation conversation,
        Member sender,
        Member target,
        List<Long> memberIds
    ) {
        List<LockedParticipant> participants = repository.lockActiveParticipantsInOrder(
            projectId,
            conversation.id(),
            memberIds
        );
        if (participants.size() != 2) {
            throw conversationNotFound();
        }
        Map<Long, Long> episodes = participants.stream().collect(
            java.util.stream.Collectors.toMap(
                LockedParticipant::memberId,
                LockedParticipant::memberEpisode
            )
        );
        if (!Objects.equals(episodes.get(sender.id()), sender.messagingEpisode())
            || !Objects.equals(episodes.get(target.id()), target.messagingEpisode())) {
            throw conversationNotFound();
        }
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
        List<Member> mentions,
        DirectParticipantSnapshot directParticipants
    ) {
        public Command {
            mentions = List.copyOf(mentions);
        }

        public Command(
            Long projectId,
            WorkspaceAccessContext context,
            Member sender,
            String conversationPublicId,
            String clientMessageKey,
            String requestDigest,
            String body,
            List<Member> mentions
        ) {
            this(
                projectId,
                context,
                sender,
                conversationPublicId,
                clientMessageKey,
                requestDigest,
                body,
                mentions,
                null
            );
        }
    }

    public record DirectParticipantSnapshot(
        Member target,
        Long lowMemberId,
        Long highMemberId
    ) {
        public DirectParticipantSnapshot {
            if (target == null || lowMemberId == null || highMemberId == null
                || lowMemberId >= highMemberId) {
                throw new IllegalArgumentException("Invalid DIRECT participant snapshot");
            }
        }
    }

    public record Result(
        Conversation conversation,
        StoredMessage message,
        boolean deduplicated
    ) {
    }
}
