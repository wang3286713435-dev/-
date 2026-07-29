package com.zhuoyu.delivery.collaboration.session.repository;

import java.util.Optional;

public interface ArchivedProjectReadRepository {

    Optional<ArchivedMessageWorkspace> findArchivedMessageWorkspace(
        Long projectId,
        Long userId
    );

    default boolean isArchivedInternalProjectMember(Long projectId, Long userId) {
        return findArchivedMessageWorkspace(projectId, userId).isPresent();
    }

    record ArchivedMessageWorkspace(
        Long projectId,
        String projectCode,
        String projectName,
        Long memberId,
        long memberAuthVersion,
        Long roleId,
        String roleCode,
        String roleName,
        String roleDescription,
        String roleType
    ) {
    }
}
