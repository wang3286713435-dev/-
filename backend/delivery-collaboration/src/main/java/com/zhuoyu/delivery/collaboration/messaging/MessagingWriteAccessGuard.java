package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * Locks the project and central authorization rows before collaboration rows,
 * then revalidates mutable membership and permissions. Callers must invoke
 * this guard from one short transaction.
 */
final class MessagingWriteAccessGuard {

    private static final String PROJECT_SCOPE = "PROJECT";

    private MessagingWriteAccessGuard() {
    }

    static DirectMembers lockDirectOpenAndRequire(
        MessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        ProjectSpaceRepository projectSpaces,
        CoreProjectMembershipSource coreMemberships,
        Long projectId,
        WorkspaceAccessContext context,
        Member requestedActor,
        Member requestedTarget
    ) {
        return lockDirectAndRequire(
            repository,
            authorization,
            projectSpaces,
            coreMemberships,
            projectId,
            context,
            requestedActor,
            requestedTarget,
            false,
            MessagingWriteAccessGuard::memberNotFound
        );
    }

    static DirectMembers lockDirectSendAndRequire(
        MessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        ProjectSpaceRepository projectSpaces,
        CoreProjectMembershipSource coreMemberships,
        Long projectId,
        WorkspaceAccessContext context,
        Member requestedActor,
        Member requestedTarget
    ) {
        return lockDirectSendAndRequire(
            repository,
            authorization,
            projectSpaces,
            coreMemberships,
            projectId,
            context,
            requestedActor,
            requestedTarget,
            List.of()
        );
    }

    static DirectMembers lockDirectSendAndRequire(
        MessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        ProjectSpaceRepository projectSpaces,
        CoreProjectMembershipSource coreMemberships,
        Long projectId,
        WorkspaceAccessContext context,
        Member requestedActor,
        Member requestedTarget,
        List<Member> requestedMentions
    ) {
        requireDirectMentionsMatch(requestedTarget, requestedMentions);
        return lockDirectAndRequire(
            repository,
            authorization,
            projectSpaces,
            coreMemberships,
            projectId,
            context,
            requestedActor,
            requestedTarget,
            requestedMentions != null && !requestedMentions.isEmpty(),
            MessagingWriteAccessGuard::conversationNotFound
        );
    }

    static MessageMembers lockDiscussionSendAndRequire(
        MessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        ProjectSpaceRepository projectSpaces,
        CoreProjectMembershipSource coreMemberships,
        Long projectId,
        WorkspaceAccessContext context,
        Member requestedActor,
        List<Member> requestedMentions
    ) {
        coreMemberships.lockProjectForShare(projectId);
        ProjectSpace space = projectSpaces.findByProjectIdForUpdate(projectId)
            .filter(candidate -> candidate.status() == ProjectSpace.Status.ACTIVE)
            .orElseThrow(MessagingWriteAccessGuard::sessionInvalid);
        if (!Objects.equals(space.projectId(), context.projectId())) {
            throw sessionInvalid();
        }
        List<Member> lockSet = lockSet(requestedActor, requestedMentions);
        List<Long> userIds = lockSet.stream().map(Member::userId).distinct().sorted().toList();
        Set<Long> activeCoreUsers = coreMemberships.lockActiveProjectMembersInOrder(
            projectId,
            userIds
        ).stream().map(CoreProjectMembershipSource.CoreProjectMemberRole::userId)
            .collect(java.util.stream.Collectors.toSet());
        if (!activeCoreUsers.contains(requestedActor.userId())) {
            throw sessionInvalid();
        }
        if (requestedMentions.stream().anyMatch(
            mention -> !activeCoreUsers.contains(mention.userId())
        )) {
            throw mentionInvalid();
        }
        Set<Long> actorView = authorization.listAllowedUserIds(
            projectId,
            List.of(requestedActor.userId()),
            "CHAT:VIEW:PROJECT",
            PROJECT_SCOPE
        );
        Set<Long> actorSend = authorization.listAllowedUserIds(
            projectId,
            List.of(requestedActor.userId()),
            "CHAT:SEND:PROJECT",
            PROJECT_SCOPE
        );
        if (!actorView.contains(requestedActor.userId())
            || !actorSend.contains(requestedActor.userId())) {
            throw actionForbidden();
        }
        if (!requestedMentions.isEmpty()) {
            Set<Long> actorMention = authorization.listAllowedUserIds(
                projectId,
                List.of(requestedActor.userId()),
                "CHAT:MENTION:PROJECT",
                PROJECT_SCOPE
            );
            if (!actorMention.contains(requestedActor.userId())) {
                throw actionForbidden();
            }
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
        requireCurrentContext(projectId, context, requestedActor, actorLock);
        Member actor = requireCurrentMember(
            repository,
            projectId,
            requestedActor,
            MessagingWriteAccessGuard::conversationNotFound
        );
        List<Member> mentions = new ArrayList<>(requestedMentions.size());
        for (Member requestedMention : requestedMentions) {
            if (lockedMembers.stream().noneMatch(
                locked -> Objects.equals(locked.memberId(), requestedMention.id())
            )) {
                throw mentionInvalid();
            }
            Member mention = requireCurrentMember(
                repository,
                projectId,
                requestedMention,
                MessagingWriteAccessGuard::mentionInvalid
            );
            if (Objects.equals(mention.id(), actor.id())) {
                throw mentionInvalid();
            }
            mentions.add(mention);
        }
        return new MessageMembers(actor, List.copyOf(mentions));
    }

    private static DirectMembers lockDirectAndRequire(
        MessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        ProjectSpaceRepository projectSpaces,
        CoreProjectMembershipSource coreMemberships,
        Long projectId,
        WorkspaceAccessContext context,
        Member requestedActor,
        Member requestedTarget,
        boolean requireMentionPermission,
        java.util.function.Supplier<BusinessException> targetUnavailable
    ) {
        coreMemberships.lockProjectForShare(projectId);
        ProjectSpace space = projectSpaces.findByProjectIdForUpdate(projectId)
            .filter(candidate -> candidate.status() == ProjectSpace.Status.ACTIVE)
            .orElseThrow(MessagingWriteAccessGuard::sessionInvalid);
        if (!Objects.equals(space.projectId(), context.projectId())) {
            throw sessionInvalid();
        }
        List<Member> lockSet = lockSet(requestedActor, List.of(requestedTarget));
        List<Long> userIds = lockSet.stream().map(Member::userId).distinct().sorted().toList();
        Set<Long> activeCoreUsers = coreMemberships.lockActiveProjectMembersInOrder(
            projectId,
            userIds
        ).stream().map(CoreProjectMembershipSource.CoreProjectMemberRole::userId)
            .collect(java.util.stream.Collectors.toSet());
        if (!activeCoreUsers.contains(requestedActor.userId())) {
            throw sessionInvalid();
        }
        if (!activeCoreUsers.contains(requestedTarget.userId())) {
            throw targetUnavailable.get();
        }
        Set<Long> chatViewUsers = authorization.listAllowedUserIds(
            projectId,
            userIds,
            "CHAT:VIEW:PROJECT",
            PROJECT_SCOPE
        );
        Set<Long> chatSendUsers = authorization.listAllowedUserIds(
            projectId,
            List.of(requestedActor.userId()),
            "CHAT:SEND:PROJECT",
            PROJECT_SCOPE
        );
        if (!chatViewUsers.contains(requestedActor.userId())
            || !chatSendUsers.contains(requestedActor.userId())) {
            throw actionForbidden();
        }
        if (!chatViewUsers.contains(requestedTarget.userId())) {
            throw targetUnavailable.get();
        }
        if (requireMentionPermission) {
            Set<Long> chatMentionUsers = authorization.listAllowedUserIds(
                projectId,
                List.of(requestedActor.userId()),
                "CHAT:MENTION:PROJECT",
                PROJECT_SCOPE
            );
            if (!chatMentionUsers.contains(requestedActor.userId())) {
                throw actionForbidden();
            }
        }
        List<Long> memberIds = lockSet.stream().map(Member::id).distinct().sorted().toList();
        List<LockedMember> lockedMembers = repository.lockInternalMembersInOrder(
            projectId,
            memberIds
        );
        LockedMember actorLock = lockedMembers.stream()
            .filter(member -> Objects.equals(member.memberId(), requestedActor.id()))
            .findFirst()
            .orElseThrow(MessagingWriteAccessGuard::sessionInvalid);
        requireCurrentContext(projectId, context, requestedActor, actorLock);
        if (lockedMembers.stream().noneMatch(
            member -> Objects.equals(member.memberId(), requestedTarget.id())
        )) {
            throw targetUnavailable.get();
        }
        Member actor = requireCurrentMember(
            repository,
            projectId,
            requestedActor,
            MessagingWriteAccessGuard::conversationNotFound
        );
        Member target = requireCurrentMember(
            repository,
            projectId,
            requestedTarget,
            targetUnavailable
        );
        return new DirectMembers(actor, target);
    }

    private static void requireDirectMentionsMatch(
        Member requestedTarget,
        List<Member> requestedMentions
    ) {
        if (requestedMentions == null || requestedMentions.isEmpty()) {
            return;
        }
        if (requestedMentions.size() != 1) {
            throw mentionInvalid();
        }
        Member mention = requestedMentions.getFirst();
        if (mention == null
            || !Objects.equals(mention.id(), requestedTarget.id())
            || !Objects.equals(mention.userId(), requestedTarget.userId())
            || !Objects.equals(mention.publicId(), requestedTarget.publicId())
            || mention.messagingEpisode() != requestedTarget.messagingEpisode()) {
            throw mentionInvalid();
        }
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

    private static Member requireCurrentMember(
        MessagingRepository repository,
        Long projectId,
        Member requested,
        java.util.function.Supplier<BusinessException> failure
    ) {
        Member current = repository.findLockedActiveInternalMember(projectId, requested.id())
            .orElseThrow(failure);
        if (!Objects.equals(current.id(), requested.id())
            || !Objects.equals(current.publicId(), requested.publicId())
            || !Objects.equals(current.userId(), requested.userId())
            || current.messagingEpisode() != requested.messagingEpisode()) {
            throw failure.get();
        }
        return current;
    }

    private static void requireCurrentContext(
        Long projectId,
        WorkspaceAccessContext context,
        Member requestedActor,
        LockedMember actorLock
    ) {
        if (!Objects.equals(context.projectId(), projectId)
            || !Objects.equals(context.memberId(), requestedActor.id())
            || !Objects.equals(context.userId(), requestedActor.userId())
            || context.memberType() != ProjectMembership.MemberType.INTERNAL
            || context.memberAuthVersion() != actorLock.authVersion()) {
            throw sessionInvalid();
        }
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

    private static BusinessException memberNotFound() {
        return new BusinessException(
            "COLLAB_MEMBER_NOT_FOUND",
            "目标成员不存在或不属于当前项目",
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

    record DirectMembers(Member actor, Member target) {
    }

    record MessageMembers(Member actor, List<Member> mentions) {
    }
}
