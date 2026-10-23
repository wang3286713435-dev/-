package com.zhuoyu.delivery.collaboration.membership.repository;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import java.util.List;
import java.util.Optional;

public interface ProjectRoleRepository {

    void seedDefaults(Long projectId, Long createdBy);

    void ensureMissingDefaults(Long projectId, Long createdBy);

    ProjectRole requireByCode(Long projectId, String roleCode);

    boolean memberHasRole(Long projectId, Long memberId, String roleCode);

    List<ProjectRole> findActiveForMember(Long projectId, Long memberId);

    List<ProjectRole> findActiveForMemberForUpdate(Long projectId, Long memberId);

    List<ProjectRole> findActiveByIds(Long projectId, List<Long> roleIds);

    Optional<ProjectRole> findByProjectAndIdForUpdate(Long projectId, Long roleId);

    List<ProjectPermission> findEffectivePermissions(Long projectId, Long memberId);

    List<ProjectPermission> findPermissionsForRoles(Long projectId, List<Long> roleIds);

    void assignIfAbsent(Long projectId, Long memberId, Long roleId, Long assignedBy);

    boolean removeAssignment(Long projectId, Long memberId, Long roleId);

    void replaceAssignments(Long projectId, Long memberId, List<Long> roleIds, Long assignedBy);

    ProjectRole createCustomRole(
        Long projectId,
        String code,
        String name,
        String description,
        List<ProjectPermission> permissions,
        Long createdBy
    );

    boolean updateCustomRole(
        Long projectId,
        Long roleId,
        String name,
        String description,
        List<ProjectPermission> permissions,
        Long updatedBy
    );

    boolean disableCustomRole(Long projectId, Long roleId);

    RoleUsage lockUsage(Long projectId, Long roleId);

    record RoleUsage(
        List<Long> activeMemberIds,
        boolean externalSubjectPresent,
        boolean effectiveInvitationPresent
    ) {

        public RoleUsage {
            activeMemberIds = List.copyOf(activeMemberIds);
        }

        public boolean inUse() {
            return !activeMemberIds.isEmpty() || effectiveInvitationPresent;
        }
    }
}
