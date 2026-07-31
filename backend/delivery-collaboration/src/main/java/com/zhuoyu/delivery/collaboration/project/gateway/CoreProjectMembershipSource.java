package com.zhuoyu.delivery.collaboration.project.gateway;

import java.util.List;

public interface CoreProjectMembershipSource {

    boolean hasActiveProjectAccess(Long projectId, Long userId);

    boolean isActiveProjectAdmin(Long projectId, Long userId);

    List<String> findActiveProjectMemberRoles(Long projectId, Long userId);

    List<CoreProjectMemberRole> findActiveProjectMembers(Long projectId);

    void lockProjectForShare(Long projectId);

    void lockProjectForUpdate(Long projectId);

    List<CoreProjectMemberRole> lockActiveProjectMembersInOrder(
        Long projectId,
        List<Long> userIds
    );

    List<CoreProjectMemberRole> lockAllProjectMembersInOrder(Long projectId);

    record CoreProjectMemberRole(Long userId, String roleCode) {
    }
}
