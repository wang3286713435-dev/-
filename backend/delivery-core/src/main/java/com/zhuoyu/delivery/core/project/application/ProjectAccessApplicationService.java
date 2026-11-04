package com.zhuoyu.delivery.core.project.application;

import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.project.dto.ProjectSummaryResponse;
import com.zhuoyu.delivery.core.project.repository.ProjectAccessRepository;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ProjectAccessApplicationService {

    private final ProjectAccessRepository projectAccessRepository;
    private final AuthorizationGateway authorization;
    private final SystemRoleApplicationService systemRoles;

    public ProjectAccessApplicationService(
        ProjectAccessRepository projectAccessRepository,
        AuthorizationGateway authorization,
        SystemRoleApplicationService systemRoles
    ) {
        this.projectAccessRepository = projectAccessRepository;
        this.authorization = authorization;
        this.systemRoles = systemRoles;
    }

    public List<AccessibleProject> listAccessibleProjects(Long userId) {
        boolean superAdmin = systemRoles.isSuperAdmin(userId);
        boolean companyManagement = !superAdmin && !authorization.usesSimpleProjectMembership() && systemRoles.isCompanyManagement(userId);
        List<AccessibleProject> candidates = superAdmin || companyManagement
            ? projectAccessRepository.findAllActiveProjects()
            : projectAccessRepository.findAccessibleProjects(userId);
        if (candidates.isEmpty()) {
            return List.of();
        }
        Set<Long> allowedProjectIds = authorization.listAllowedProjectIds(
            userId,
            candidates.stream().map(AccessibleProject::id).toList(),
            "CORE_PROJECT_SWITCH",
            "PROJECT"
        );
        return candidates.stream()
            .filter(project -> allowedProjectIds.contains(project.id()))
            .map(project -> superAdmin
                ? withSystemRole(project, "SUPER_ADMIN", "超级管理员系统授权")
                : companyManagement
                    ? withSystemRole(project, "COMPANY_MANAGEMENT", "公司管理层系统授权")
                    : authorization.usesSimpleProjectMembership()
                        ? withSystemRole(project, "EMPLOYEE", "项目成员") : project)
            .distinct()
            .toList();
    }

    public AccessibleProject requireAccessibleProject(Long userId, Long projectId) {
        boolean superAdmin = systemRoles.isSuperAdmin(userId);
        boolean companyManagement = !superAdmin && !authorization.usesSimpleProjectMembership() && systemRoles.isCompanyManagement(userId);
        AccessibleProject project = (superAdmin || companyManagement
            ? projectAccessRepository.findActiveProject(projectId)
            : projectAccessRepository.findAccessibleProject(userId, projectId))
            .orElseThrow(ProjectAccessApplicationService::projectNotFound);
        if (!authorization.authorize(
            userId,
            projectId,
            "CORE_PROJECT_SWITCH",
            "PROJECT"
        ).allowed()) {
            throw projectNotFound();
        }
        if (superAdmin) {
            return withSystemRole(project, "SUPER_ADMIN", "超级管理员系统授权");
        }
        if (companyManagement) {
            return withSystemRole(project, "COMPANY_MANAGEMENT", "公司管理层系统授权");
        }
        return authorization.usesSimpleProjectMembership()
            ? withSystemRole(project, "EMPLOYEE", "项目成员") : project;
    }

    public ProjectSummaryResponse toResponse(AccessibleProject project) {
        return new ProjectSummaryResponse(
            project.id(),
            project.code(),
            project.name(),
            project.industryType(),
            project.status(),
            project.projectManagerName(),
            project.roleCode(),
            project.roleName()
        );
    }

    private static AccessibleProject withSystemRole(
        AccessibleProject project,
        String roleCode,
        String roleName
    ) {
        return new AccessibleProject(
            project.id(),
            project.code(),
            project.name(),
            project.industryType(),
            project.status(),
            project.projectManagerName(),
            roleCode,
            roleName
        );
    }

    private static BusinessException projectNotFound() {
        return new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "当前项目不存在或无权访问",
            HttpStatus.NOT_FOUND
        );
    }
}
