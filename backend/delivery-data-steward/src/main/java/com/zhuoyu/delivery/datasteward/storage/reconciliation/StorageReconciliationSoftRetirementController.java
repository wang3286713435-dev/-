package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.RollbackRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.SoftRetirementExecutionResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.SoftRetirementPreviewResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.SoftRetirementRequest;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward")
public class StorageReconciliationSoftRetirementController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final StorageReconciliationSoftRetirementApplicationService applicationService;

    public StorageReconciliationSoftRetirementController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        StorageReconciliationSoftRetirementApplicationService applicationService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.applicationService = applicationService;
    }

    @PostMapping("/storage-reconciliation-batches/{batchId}/soft-retirement:preview")
    public ApiResponse<SoftRetirementPreviewResponse> preview(
        @PathVariable Long batchId,
        @RequestBody SoftRetirementRequest request
    ) {
        return ApiResponse.success(applicationService.preview(currentUserId(), batchId, request));
    }

    @PostMapping("/storage-reconciliation-batches/{batchId}/soft-retirement:execute")
    public ApiResponse<SoftRetirementExecutionResponse> execute(
        @PathVariable Long batchId,
        @RequestBody SoftRetirementRequest request
    ) {
        return ApiResponse.success(applicationService.execute(currentUserId(), batchId, request));
    }

    @GetMapping("/storage-reconciliation-executions")
    public ApiResponse<List<SoftRetirementExecutionResponse>> list(@RequestParam Long batchId) {
        return ApiResponse.success(applicationService.list(currentUserId(), batchId));
    }

    @GetMapping("/storage-reconciliation-executions/{executionId}")
    public ApiResponse<SoftRetirementExecutionResponse> get(@PathVariable Long executionId) {
        return ApiResponse.success(applicationService.get(currentUserId(), executionId));
    }

    @PostMapping("/storage-reconciliation-executions/{executionId}:rollback")
    public ApiResponse<SoftRetirementExecutionResponse> rollback(
        @PathVariable Long executionId,
        @RequestBody RollbackRequest request
    ) {
        return ApiResponse.success(applicationService.rollback(currentUserId(), executionId, request));
    }

    private Long currentUserId() {
        return securityPrincipalAccessor.requireCurrentPrincipal().userId();
    }
}
