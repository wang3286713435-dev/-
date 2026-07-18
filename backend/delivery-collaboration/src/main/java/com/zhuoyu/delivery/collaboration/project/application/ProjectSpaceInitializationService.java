package com.zhuoyu.delivery.collaboration.project.application;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectSpaceInitializationService {

    private final ProjectSpaceRepository projectSpaceRepository;
    private final CoreProjectMembershipSource coreProjectMembershipSource;
    private final ProjectRoleRepository projectRoleRepository;
    private final ProjectTeamReconciliationService reconciliationService;

    public ProjectSpaceInitializationService(
        ProjectSpaceRepository projectSpaceRepository,
        CoreProjectMembershipSource coreProjectMembershipSource,
        ProjectRoleRepository projectRoleRepository,
        ProjectTeamReconciliationService reconciliationService
    ) {
        this.projectSpaceRepository = projectSpaceRepository;
        this.coreProjectMembershipSource = coreProjectMembershipSource;
        this.projectRoleRepository = projectRoleRepository;
        this.reconciliationService = reconciliationService;
    }

    @Transactional
    public ProjectSpaceInitializationResult initialize(Long projectId, Long actorUserId) {
        requireProjectAccess(projectId, actorUserId);
        boolean created = projectSpaceRepository.insertIfAbsent(projectId, actorUserId);
        ProjectSpace projectSpace = projectSpaceRepository.findByProjectIdForUpdate(projectId)
            .orElseThrow(() -> new IllegalStateException("项目协同空间初始化失败"));
        requireProjectAccess(projectId, actorUserId);
        if (created) {
            projectRoleRepository.seedDefaults(projectId, projectSpace.initializedBy());
        }
        var reconciliation = reconciliationService.reconcileProject(projectId);
        return new ProjectSpaceInitializationResult(
            projectSpace,
            created,
            reconciliation.authoritativeMemberCount()
        );
    }

    private void requireProjectAccess(Long projectId, Long actorUserId) {
        if (!coreProjectMembershipSource.hasActiveProjectAccess(projectId, actorUserId)) {
            throw new BusinessException(
                "COLLAB_PROJECT_ACCESS_REQUIRED",
                "当前员工没有该项目的访问权限",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
