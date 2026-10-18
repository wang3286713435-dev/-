package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationDryRunRequest;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationExecuteRequest;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationResponse;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureReclassificationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupDetailResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupListResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupResolveRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceRecoveryRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceRecoveryResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.ConfirmedRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.GovernanceBatchResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.GovernanceItemResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.GovernancePreviewResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.RelocationAmbiguityItemResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.RelocationSelectionRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.ReviewRequest;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.api.PageResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward")
public class StorageReconciliationGovernanceController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final StorageReconciliationGovernanceApplicationService applicationService;
    private final StorageRelocationAmbiguityApplicationService ambiguityApplicationService;
    private final StorageObjectificationFailureReclassificationService
        failureReclassificationService;
    private final StorageFileSourceGovernanceApplicationService
        fileSourceGovernanceApplicationService;

    public StorageReconciliationGovernanceController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        StorageReconciliationGovernanceApplicationService applicationService,
        StorageRelocationAmbiguityApplicationService ambiguityApplicationService,
        StorageObjectificationFailureReclassificationService failureReclassificationService,
        StorageFileSourceGovernanceApplicationService
            fileSourceGovernanceApplicationService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.applicationService = applicationService;
        this.ambiguityApplicationService = ambiguityApplicationService;
        this.failureReclassificationService = failureReclassificationService;
        this.fileSourceGovernanceApplicationService =
            fileSourceGovernanceApplicationService;
    }

    @PostMapping("/projects/{projectId}/storage-reconciliation-batches:preview")
    public ApiResponse<GovernancePreviewResponse> preview(@PathVariable Long projectId) {
        return ApiResponse.success(applicationService.preview(currentUserId(), projectId));
    }

    @PostMapping("/projects/{projectId}/storage-reconciliation-batches")
    public ApiResponse<GovernanceBatchResponse> create(
        @PathVariable Long projectId,
        @RequestBody ConfirmedRequest request
    ) {
        return ApiResponse.success(applicationService.create(
            currentUserId(), projectId, request == null ? null : request.confirmed()));
    }

    @GetMapping("/projects/{projectId}/storage-reconciliation-batches")
    public ApiResponse<List<GovernanceBatchResponse>> list(@PathVariable Long projectId) {
        return ApiResponse.success(applicationService.list(currentUserId(), projectId));
    }

    @GetMapping("/storage-reconciliation-batches/{batchId}")
    public ApiResponse<GovernanceBatchResponse> get(@PathVariable Long batchId) {
        return ApiResponse.success(applicationService.get(currentUserId(), batchId));
    }

    @GetMapping("/storage-reconciliation-batches/{batchId}/items")
    public ApiResponse<PageResponse<GovernanceItemResponse>> items(
        @PathVariable Long batchId,
        @RequestParam(required = false) String matchStatus,
        @RequestParam(required = false) String reviewStatus,
        @RequestParam(required = false) Boolean blockedOnly,
        @RequestParam(defaultValue = "1") Integer pageNo,
        @RequestParam(defaultValue = "20") Integer pageSize
    ) {
        return ApiResponse.success(applicationService.items(
            currentUserId(), batchId, matchStatus, reviewStatus, blockedOnly, pageNo, pageSize));
    }

    @PutMapping("/storage-reconciliation-batches/{batchId}/items/{itemId}/review")
    public ApiResponse<GovernanceItemResponse> review(
        @PathVariable Long batchId,
        @PathVariable Long itemId,
        @RequestBody ReviewRequest request
    ) {
        return ApiResponse.success(applicationService.review(currentUserId(), batchId, itemId, request));
    }

    @PostMapping("/storage-reconciliation-batches/{batchId}:cancel")
    public ApiResponse<GovernanceBatchResponse> cancel(
        @PathVariable Long batchId,
        @RequestBody ConfirmedRequest request
    ) {
        return ApiResponse.success(applicationService.cancel(
            currentUserId(), batchId, request == null ? null : request.confirmed()));
    }

    @GetMapping("/projects/{projectId}/storage-relocation-ambiguities")
    public ApiResponse<PageResponse<RelocationAmbiguityItemResponse>> relocationAmbiguities(
        @PathVariable Long projectId,
        @RequestParam(defaultValue = "1") Integer pageNo,
        @RequestParam(defaultValue = "20") Integer pageSize
    ) {
        return ApiResponse.success(ambiguityApplicationService.list(
            currentUserId(), projectId, pageNo, pageSize));
    }

    @PutMapping(
        "/projects/{projectId}/storage-relocation-ambiguities/{batchId}/items/{itemId}:resolve")
    public ApiResponse<RelocationAmbiguityItemResponse> resolveRelocationAmbiguity(
        @PathVariable Long projectId,
        @PathVariable Long batchId,
        @PathVariable Long itemId,
        @RequestBody RelocationSelectionRequest request
    ) {
        return ApiResponse.success(ambiguityApplicationService.resolve(
            currentUserId(), projectId, batchId, itemId, request));
    }

    @PostMapping("/file-source-governance/failure-pool:reclassify-dry-run")
    public ApiResponse<ReclassificationResponse> dryRunFailurePoolReclassification(
        @RequestBody(required = false) ReclassificationDryRunRequest request
    ) {
        return ApiResponse.success(failureReclassificationService.dryRun(
            currentUserId(), request));
    }

    @PostMapping("/file-source-governance/failure-pool:reclassify")
    public ApiResponse<ReclassificationResponse> executeFailurePoolReclassification(
        @RequestBody ReclassificationExecuteRequest request
    ) {
        return ApiResponse.success(failureReclassificationService.execute(
            currentUserId(), request));
    }

    @GetMapping("/file-source-governance/groups")
    public ApiResponse<GovernanceGroupListResponse> fileSourceGovernanceGroups(
        @RequestParam(required = false) Long projectId,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String disposition,
        @RequestParam(defaultValue = "1") Integer pageNo,
        @RequestParam(defaultValue = "20") Integer pageSize
    ) {
        return ApiResponse.success(fileSourceGovernanceApplicationService.list(
            currentUserId(), projectId, status, disposition, pageNo, pageSize));
    }

    @GetMapping("/file-source-governance/groups/{groupId}")
    public ApiResponse<GovernanceGroupDetailResponse> fileSourceGovernanceGroup(
        @PathVariable String groupId
    ) {
        return ApiResponse.success(fileSourceGovernanceApplicationService.get(
            currentUserId(), groupId));
    }

    @PostMapping("/file-source-governance/groups/{groupId}:resolve")
    public ApiResponse<GovernanceGroupDetailResponse> resolveFileSourceGovernanceGroup(
        @PathVariable String groupId,
        @RequestBody GovernanceGroupResolveRequest request
    ) {
        return ApiResponse.success(fileSourceGovernanceApplicationService.resolve(
            currentUserId(), groupId, request));
    }

    @PostMapping("/file-source-governance/executions/{executionId}:restore")
    public ApiResponse<GovernanceRecoveryResponse> restoreStaleLedgerRetirement(
        @PathVariable Long executionId,
        @RequestBody GovernanceRecoveryRequest request
    ) {
        return ApiResponse.success(
            fileSourceGovernanceApplicationService.restoreStaleLedgerRetirement(
                currentUserId(), executionId, request));
    }

    private Long currentUserId() {
        return securityPrincipalAccessor.requireCurrentPrincipal().userId();
    }
}
