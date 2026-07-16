package com.zhuoyu.delivery.collaboration.membership.repository;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import java.util.Optional;

public interface ProjectMembershipRepository {

    ProjectMembership upsertActiveInternal(Long projectId, Long userId, Long invitedBy);

    Optional<ProjectMembership> findActiveByProjectAndUser(Long projectId, Long userId);

    Optional<ProjectMembership> findByProjectAndId(Long projectId, Long memberId);

    boolean isLastActiveProjectOwnerForUpdate(Long projectId, Long memberId);

    boolean disable(Long projectId, Long memberId);

    boolean incrementAuthVersion(Long projectId, Long memberId);
}
