package com.zhuoyu.delivery.collaboration.membership.repository;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectUnit;
import java.util.Optional;

public interface ProjectUnitRepository {

    ProjectUnit create(
        Long projectId,
        String code,
        String name,
        ProjectUnit.Type type,
        Long createdBy
    );

    Optional<ProjectUnit> findByProjectAndIdForUpdate(Long projectId, Long unitId);

    boolean update(Long projectId, Long unitId, String name, ProjectUnit.Type type);

    boolean disable(Long projectId, Long unitId);

    UnitUsage lockUsage(Long projectId, Long unitId);

    record UnitUsage(boolean activeMemberPresent, boolean effectiveInvitationPresent) {

        public boolean inUse() {
            return activeMemberPresent || effectiveInvitationPresent;
        }
    }
}
