package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationDtos.OverviewResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationDtos.ProjectResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward")
public class StorageReconciliationController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final StorageReconciliationApplicationService applicationService;

    public StorageReconciliationController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        StorageReconciliationApplicationService applicationService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.applicationService = applicationService;
    }

    @GetMapping("/storage-reconciliation/overview")
    public ApiResponse<OverviewResponse> overview() {
        return ApiResponse.success(applicationService.overview(currentUserId()));
    }

    @GetMapping("/projects/{projectId}/storage-reconciliation")
    public ApiResponse<ProjectResponse> project(@PathVariable Long projectId) {
        return ApiResponse.success(applicationService.project(currentUserId(), projectId));
    }

    @PostMapping("/projects/{projectId}/storage-reconciliation:dry-run")
    public ApiResponse<ProjectResponse> dryRun(@PathVariable Long projectId) {
        return ApiResponse.success(applicationService.dryRun(currentUserId(), projectId));
    }

    private Long currentUserId() {
        return securityPrincipalAccessor.requireCurrentPrincipal().userId();
    }
}
