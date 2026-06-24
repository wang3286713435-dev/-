package com.zhuoyu.delivery.datasteward.project.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncHealthResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncResponse;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileFeishuSyncApplicationService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward/projects/business-profiles/feishu-sync")
public class ProjectBusinessProfileFeishuSyncController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final ProjectBusinessProfileFeishuSyncApplicationService applicationService;

    public ProjectBusinessProfileFeishuSyncController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        ProjectBusinessProfileFeishuSyncApplicationService applicationService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.applicationService = applicationService;
    }

    @GetMapping("/health")
    public ApiResponse<ProjectBusinessProfileFeishuSyncHealthResponse> health() {
        return ApiResponse.success(applicationService.health(currentUserId()));
    }

    @PostMapping("/preview")
    public ApiResponse<ProjectBusinessProfileFeishuSyncResponse> preview(
        @RequestBody(required = false) ProjectBusinessProfileFeishuSyncRequest request
    ) {
        return ApiResponse.success(applicationService.preview(currentUserId(), request));
    }

    @PostMapping("/apply")
    public ApiResponse<ProjectBusinessProfileFeishuSyncResponse> apply(
        @RequestBody ProjectBusinessProfileFeishuSyncRequest request
    ) {
        return ApiResponse.success(applicationService.apply(currentUserId(), request));
    }

    private Long currentUserId() {
        return securityPrincipalAccessor.requireCurrentPrincipal().userId();
    }
}
