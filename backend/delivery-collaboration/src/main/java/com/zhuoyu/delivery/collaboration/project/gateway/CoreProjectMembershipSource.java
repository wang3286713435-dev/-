package com.zhuoyu.delivery.collaboration.project.gateway;

import java.util.List;

public interface CoreProjectMembershipSource {

    boolean isActiveProjectAdmin(Long projectId, Long userId);

    List<CoreProjectMemberRole> findActiveProjectMembers(Long projectId);

    record CoreProjectMemberRole(Long userId, String roleCode) {
    }
}
