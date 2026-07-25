package com.zhuoyu.delivery.core.projectrole.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.projectrole.application.ProjectRoleTemplateApplicationService;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectPermissionResponse;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/core")
public class ProjectRoleTemplateController {

    private final SecurityPrincipalAccessor principalAccessor;
    private final ProjectRoleTemplateApplicationService service;

    public ProjectRoleTemplateController(
        SecurityPrincipalAccessor principalAccessor,
        ProjectRoleTemplateApplicationService service
    ) {
        this.principalAccessor = principalAccessor;
        this.service = service;
    }

    @GetMapping("/project-role-templates")
    public ApiResponse<List<ProjectRoleTemplateResponse>> listTemplates() {
        var principal = principalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(service.listTemplates(principal.userId()));
    }

    @GetMapping("/project-role-templates/{roleCode}")
    public ApiResponse<ProjectRoleTemplateResponse> getTemplate(@PathVariable String roleCode) {
        var principal = principalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(service.getTemplate(principal.userId(), roleCode));
    }

    @GetMapping("/project-permissions")
    public ApiResponse<List<ProjectPermissionResponse>> listPermissions() {
        var principal = principalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(service.listPermissions(principal.userId()));
    }
}
