package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * Revalidates mutable membership and central permissions after locking the
 * member row. Callers must invoke this guard from one short transaction.
 */
final class MessagingWriteAccessGuard {

    private static final String PROJECT_SCOPE = "PROJECT";

    private MessagingWriteAccessGuard() {
    }

    static Member lockAndRequire(
        MessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        Long projectId,
        WorkspaceAccessContext context,
        Member requestedActor,
        List<Member> relatedMembers,
        String permission
    ) {
        List<Member> lockSet = lockSet(requestedActor, relatedMembers);
        List<Long> userIds = lockSet.stream().map(Member::userId).distinct().sorted().toList();
        List<Long> lockedUsers = repository.lockCoreUsersInOrder(userIds);
        if (!lockedUsers.contains(requestedActor.userId())) {
            throw sessionInvalid();
        }
        List<Long> memberIds = lockSet.stream().map(Member::id).distinct().sorted().toList();
        List<LockedMember> lockedMembers = repository.lockInternalMembersInOrder(
            projectId,
            memberIds
        );
        LockedMember actorLock = lockedMembers.stream()
            .filter(member -> Objects.equals(member.memberId(), requestedActor.id()))
            .findFirst()
            .orElseThrow(MessagingWriteAccessGuard::conversationNotFound);
        if (!Objects.equals(context.projectId(), projectId)
            || !Objects.equals(context.memberId(), requestedActor.id())
            || !Objects.equals(context.userId(), requestedActor.userId())
            || context.memberType() != ProjectMembership.MemberType.INTERNAL
            || context.memberAuthVersion() != actorLock.authVersion()) {
            throw sessionInvalid();
        }

        Member current;
        try {
            current = repository.findLockedActiveInternalMember(projectId, requestedActor.id())
                .orElseThrow(MessagingMemberUnavailableException::new);
        } catch (MessagingMemberUnavailableException exception) {
            throw conversationNotFound();
        }
        if (!Objects.equals(current.publicId(), requestedActor.publicId())
            || !Objects.equals(current.userId(), requestedActor.userId())
            || current.messagingEpisode() != requestedActor.messagingEpisode()) {
            throw conversationNotFound();
        }

        requirePermission(authorization, context, projectId, permission);
        return current;
    }

    static void requirePermission(
        ProjectAuthorizationApplicationService authorization,
        WorkspaceAccessContext context,
        Long projectId,
        String permission
    ) {
        try {
            authorization.requireAllowed(
                context.userId(),
                projectId,
                permission,
                PROJECT_SCOPE
            );
        } catch (BusinessException exception) {
            throw actionForbidden();
        }
    }

    private static List<Member> lockSet(Member actor, List<Member> relatedMembers) {
        Map<Long, Member> byMemberId = new LinkedHashMap<>();
        List<Member> requested = new ArrayList<>();
        requested.add(actor);
        if (relatedMembers != null) {
            requested.addAll(relatedMembers);
        }
        for (Member member : requested) {
            Member existing = byMemberId.putIfAbsent(member.id(), member);
            if (existing != null
                && (!Objects.equals(existing.userId(), member.userId())
                || !Objects.equals(existing.publicId(), member.publicId())
                || existing.messagingEpisode() != member.messagingEpisode())) {
                throw conversationNotFound();
            }
        }
        return List.copyOf(byMemberId.values());
    }

    private static BusinessException conversationNotFound() {
        return new BusinessException(
            "COLLAB_CONVERSATION_NOT_FOUND",
            "目标对话不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException sessionInvalid() {
        return new BusinessException(
            "COLLABORATION_SESSION_INVALID",
            "协同工作区会话无效或已过期",
            HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException actionForbidden() {
        return new BusinessException(
            "COLLAB_ACTION_FORBIDDEN",
            "当前项目角色无权执行此操作",
            HttpStatus.FORBIDDEN
        );
    }
}
