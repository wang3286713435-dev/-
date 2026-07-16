package com.zhuoyu.delivery.collaboration.membership.repository;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import java.util.List;

public interface ProjectRoleRepository {

    void seedDefaults(Long projectId, Long createdBy);

    ProjectRole requireByCode(Long projectId, String roleCode);

    boolean memberHasRole(Long projectId, Long memberId, String roleCode);

    List<ProjectRole> findActiveForMember(Long projectId, Long memberId);

    List<ProjectRole> findActiveByIds(Long projectId, List<Long> roleIds);

    List<ProjectPermission> findEffectivePermissions(Long projectId, Long memberId);

    List<ProjectPermission> findPermissionsForRoles(Long projectId, List<Long> roleIds);

    void assignIfAbsent(Long projectId, Long memberId, Long roleId, Long assignedBy);

    void replaceAssignments(Long projectId, Long memberId, List<Long> roleIds, Long assignedBy);

    ProjectRole createCustomRole(
        Long projectId,
        String code,
        String name,
        String description,
        List<ProjectPermission> permissions,
        Long createdBy
    );
}
