package com.zhuoyu.delivery.collaboration.membership.repository;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import java.util.List;
import java.util.Optional;

public interface ProjectMembershipRepository {

    ProjectMembership upsertActiveInternal(Long projectId, Long userId, Long invitedBy);

    Optional<ProjectMembership> findActiveByProjectAndUser(Long projectId, Long userId);

    Optional<ProjectMembership> findByProjectAndId(Long projectId, Long memberId);

    Optional<ProjectMembership> findByProjectAndIdForUpdate(Long projectId, Long memberId);

    List<ProjectMembership> findInternalByProjectForUpdate(Long projectId);

    Optional<ProjectMembership> findInternalByProjectAndUserForUpdate(Long projectId, Long userId);

    boolean isLastActiveProjectOwnerForUpdate(Long projectId, Long memberId);

    boolean disable(Long projectId, Long memberId);

    boolean reactivateInternal(Long projectId, Long memberId, Long invitedBy);

    boolean incrementAuthVersion(Long projectId, Long memberId);

    boolean updateUnitAndIncrementAuthVersion(Long projectId, Long memberId, Long unitId);
}
