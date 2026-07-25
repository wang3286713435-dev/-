package com.zhuoyu.delivery.core.projectrole.application;

import com.zhuoyu.delivery.core.projectrole.dto.ProjectPermissionResponse;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateResponse;
import com.zhuoyu.delivery.core.projectrole.repository.ProjectRoleTemplateRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ProjectRoleTemplateApplicationService {

    private final ProjectRoleTemplateRepository repository;
    private final SystemRoleApplicationService systemRoles;

    public ProjectRoleTemplateApplicationService(
        ProjectRoleTemplateRepository repository,
        SystemRoleApplicationService systemRoles
    ) {
        this.repository = repository;
        this.systemRoles = systemRoles;
    }

    public List<ProjectRoleTemplateResponse> listTemplates(Long operatorId) {
        systemRoles.requireSuperAdmin(operatorId);
        return repository.findTemplates();
    }

    public ProjectRoleTemplateResponse getTemplate(Long operatorId, String roleCode) {
        systemRoles.requireSuperAdmin(operatorId);
        String normalizedRoleCode = normalizeRoleCode(roleCode);
        return repository.findTemplate(normalizedRoleCode)
            .orElseThrow(() -> new BusinessException(
                "CORE_PROJECT_ROLE_TEMPLATE_NOT_FOUND",
                "项目角色模板不存在",
                HttpStatus.NOT_FOUND
            ));
    }

    public List<ProjectPermissionResponse> listPermissions(Long operatorId) {
        systemRoles.requireSuperAdmin(operatorId);
        return repository.findPermissions();
    }

    private String normalizeRoleCode(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            throw new BusinessException(
                "CORE_PROJECT_ROLE_TEMPLATE_CODE_REQUIRED",
                "项目角色代码不能为空",
                HttpStatus.BAD_REQUEST
            );
        }
        return roleCode.trim().toUpperCase(Locale.ROOT);
    }
}
