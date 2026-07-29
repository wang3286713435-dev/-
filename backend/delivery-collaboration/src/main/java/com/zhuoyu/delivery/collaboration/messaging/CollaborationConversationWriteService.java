package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ConversationView;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ReadPosition;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.StoredMessage;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns the short database transactions for conversation mutations. Identity,
 * project membership and capability checks must finish before this bean is
 * called so a request never holds one pool connection while waiting for the
 * independent membership-reconciliation transaction to borrow another.
 */
@Service
public class CollaborationConversationWriteService {

    private final MessagingRepository repository;
    private final ProjectAuthorizationApplicationService authorization;

    public CollaborationConversationWriteService(
        MessagingRepository repository,
        ProjectAuthorizationApplicationService authorization
    ) {
        this.repository = repository;
        this.authorization = authorization;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OpenDirectResult openDirect(OpenDirectCommand command) {
        if (command.actor().publicId().equals(command.target().publicId())) {
            throw new BusinessException(
                "COLLAB_DIRECT_SELF_NOT_ALLOWED",
                "不能与自己创建一对一对话",
                HttpStatus.BAD_REQUEST
            );
        }
        Member requestedTarget = command.target();
        Member actor = MessagingWriteAccessGuard.lockAndRequire(
            repository,
            authorization,
            command.projectId(),
            command.context(),
            command.actor(),
            List.of(requestedTarget),
            "CHAT:SEND:PROJECT"
        );
        Member target = repository.findLockedActiveInternalMember(
            command.projectId(),
            requestedTarget.id()
        ).orElseThrow(CollaborationConversationWriteService::memberNotFound);
        if (!Objects.equals(target.id(), requestedTarget.id())
            || !Objects.equals(target.userId(), requestedTarget.userId())
            || target.messagingEpisode() != requestedTarget.messagingEpisode()) {
            throw memberNotFound();
        }
        Conversation conversation = repository.openDirect(command.projectId(), actor, target);
        ConversationView view = repository.describeVisibleConversation(
            command.projectId(),
            conversation,
            actor
        );
        return new OpenDirectResult(view);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdvanceReadResult advanceReadPosition(AdvanceReadCommand command) {
        Member actor = MessagingWriteAccessGuard.lockAndRequire(
            repository,
            authorization,
            command.projectId(),
            command.context(),
            command.actor(),
            List.of(),
            "CHAT:VIEW:PROJECT"
        );
        Conversation conversation = repository.findVisibleConversation(
            command.projectId(),
            command.conversationPublicId(),
            actor
        ).orElseThrow(CollaborationConversationWriteService::conversationNotFound);
        StoredMessage requested = repository.findMessageByPublicId(
            command.projectId(),
            conversation,
            actor,
            command.messagePublicId()
        ).orElseThrow(CollaborationConversationWriteService::conversationNotFound);
        ReadPosition position = repository.advanceReadPosition(
            command.projectId(),
            conversation,
            actor,
            requested,
            command.readAt()
        );
        return new AdvanceReadResult(conversation, position);
    }

    private static BusinessException memberNotFound() {
        return new BusinessException(
            "COLLAB_MEMBER_NOT_FOUND",
            "目标成员不存在或不属于当前项目",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException conversationNotFound() {
        return new BusinessException(
            "COLLAB_CONVERSATION_NOT_FOUND",
            "目标对话不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    public record OpenDirectCommand(
        Long projectId,
        WorkspaceAccessContext context,
        Member actor,
        Member target
    ) {
    }

    public record OpenDirectResult(ConversationView view) {
    }

    public record AdvanceReadCommand(
        Long projectId,
        WorkspaceAccessContext context,
        Member actor,
        String conversationPublicId,
        String messagePublicId,
        Instant readAt
    ) {
    }

    public record AdvanceReadResult(Conversation conversation, ReadPosition position) {
    }
}
