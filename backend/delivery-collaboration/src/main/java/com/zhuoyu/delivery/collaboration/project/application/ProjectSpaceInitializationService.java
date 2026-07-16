package com.zhuoyu.delivery.collaboration.project.application;

import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectSpaceInitializationService {

    private final ProjectSpaceRepository projectSpaceRepository;
    private final CoreProjectMembershipSource coreProjectMembershipSource;
    private final ProjectMembershipRepository projectMembershipRepository;
    private final ProjectRoleRepository projectRoleRepository;

    public ProjectSpaceInitializationService(
        ProjectSpaceRepository projectSpaceRepository,
        CoreProjectMembershipSource coreProjectMembershipSource,
        ProjectMembershipRepository projectMembershipRepository,
        ProjectRoleRepository projectRoleRepository
    ) {
        this.projectSpaceRepository = projectSpaceRepository;
        this.coreProjectMembershipSource = coreProjectMembershipSource;
        this.projectMembershipRepository = projectMembershipRepository;
        this.projectRoleRepository = projectRoleRepository;
    }

    @Transactional
    public ProjectSpaceInitializationResult initialize(Long projectId, Long actorUserId) {
        if (!coreProjectMembershipSource.isActiveProjectAdmin(projectId, actorUserId)) {
            throw new BusinessException(
                "COLLAB_PROJECT_ADMIN_REQUIRED",
                "只有当前项目负责人可以开通协同空间",
                HttpStatus.FORBIDDEN
            );
        }
        boolean created = projectSpaceRepository.insertIfAbsent(projectId, actorUserId);
        ProjectSpace projectSpace = projectSpaceRepository.findByProjectId(projectId)
            .orElseThrow(() -> new IllegalStateException("项目协同空间初始化失败"));
        if (!created) {
            return new ProjectSpaceInitializationResult(projectSpace, false, 0);
        }
        projectRoleRepository.seedDefaults(projectId, actorUserId);
        ProjectRole ownerRole = projectRoleRepository.requireByCode(projectId, SystemRoleCode.PROJECT_OWNER.code());
        ProjectRole participantRole = projectRoleRepository.requireByCode(projectId, SystemRoleCode.PARTICIPANT.code());
        Map<Long, SystemRoleCode> importedRoles = mapImportedRoles(
            coreProjectMembershipSource.findActiveProjectMembers(projectId)
        );
        importedRoles.forEach((userId, roleCode) -> {
            ProjectMembership membership = projectMembershipRepository.upsertActiveInternal(
                projectId,
                userId,
                actorUserId
            );
            Long roleId = roleCode == SystemRoleCode.PROJECT_OWNER ? ownerRole.id() : participantRole.id();
            projectRoleRepository.assignIfAbsent(projectId, membership.id(), roleId, actorUserId);
        });
        return new ProjectSpaceInitializationResult(projectSpace, true, importedRoles.size());
    }

    private static Map<Long, SystemRoleCode> mapImportedRoles(Iterable<CoreProjectMemberRole> sourceRoles) {
        Map<Long, SystemRoleCode> mappedRoles = new LinkedHashMap<>();
        for (CoreProjectMemberRole sourceRole : sourceRoles) {
            mappedRoles.merge(
                sourceRole.userId(),
                mapSourceRole(sourceRole.roleCode()),
                (current, incoming) -> current == SystemRoleCode.PROJECT_OWNER || incoming == SystemRoleCode.PROJECT_OWNER
                    ? SystemRoleCode.PROJECT_OWNER
                    : SystemRoleCode.PARTICIPANT
            );
        }
        return mappedRoles;
    }

    private static SystemRoleCode mapSourceRole(String coreRoleCode) {
        return "PROJECT_ADMIN".equals(coreRoleCode)
            ? SystemRoleCode.PROJECT_OWNER
            : SystemRoleCode.PARTICIPANT;
    }
}
