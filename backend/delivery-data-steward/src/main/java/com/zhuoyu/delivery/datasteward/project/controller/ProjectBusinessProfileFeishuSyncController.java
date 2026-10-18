package com.zhuoyu.delivery.datasteward.project.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuBindingListResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuBindingRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuBindingResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuWritebackResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncHealthResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfilePaymentRiskReminder;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileFeishuSyncApplicationService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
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

    @PostMapping("/bindings")
    public ApiResponse<ProjectBusinessProfileFeishuBindingListResponse> bindings(
        @RequestBody(required = false) ProjectBusinessProfileFeishuSyncRequest request
    ) {
        return ApiResponse.success(applicationService.bindings(currentUserId(), request));
    }

    @PostMapping("/bindings:preview-sync")
    public ApiResponse<ProjectBusinessProfileFeishuSyncResponse> previewBoundSync(
        @RequestBody(required = false) ProjectBusinessProfileFeishuSyncRequest request
    ) {
        return ApiResponse.success(applicationService.previewBoundSync(currentUserId(), request));
    }

    @PostMapping("/bindings:sync")
    public ApiResponse<ProjectBusinessProfileFeishuSyncResponse> syncBound(
        @RequestBody ProjectBusinessProfileFeishuSyncRequest request
    ) {
        return ApiResponse.success(applicationService.syncBound(currentUserId(), request));
    }

    @PostMapping("/bindings:preview-push")
    public ApiResponse<ProjectBusinessProfileFeishuWritebackResponse> previewBoundWriteback(
        @RequestBody(required = false) ProjectBusinessProfileFeishuSyncRequest request
    ) {
        return ApiResponse.success(applicationService.previewBoundWriteback(currentUserId(), request));
    }

    @PostMapping("/bindings:push")
    public ApiResponse<ProjectBusinessProfileFeishuWritebackResponse> pushBoundWriteback(
        @RequestBody ProjectBusinessProfileFeishuSyncRequest request
    ) {
        return ApiResponse.success(applicationService.pushBoundWriteback(currentUserId(), request));
    }

    @GetMapping("/payment-risks")
    public ApiResponse<List<ProjectBusinessProfilePaymentRiskReminder>> paymentRisks() {
        return ApiResponse.success(applicationService.paymentRisks(currentUserId()));
    }

    @PostMapping("/bindings:bind")
    public ApiResponse<ProjectBusinessProfileFeishuBindingResponse> bind(
        @RequestBody ProjectBusinessProfileFeishuBindingRequest request
    ) {
        return ApiResponse.success(applicationService.bind(currentUserId(), request));
    }

    @PostMapping("/bindings:unbind")
    public ApiResponse<ProjectBusinessProfileFeishuBindingResponse> unbind(
        @RequestBody ProjectBusinessProfileFeishuBindingRequest request
    ) {
        return ApiResponse.success(applicationService.unbind(currentUserId(), request));
    }

    private Long currentUserId() {
        return securityPrincipalAccessor.requireCurrentPrincipal().userId();
    }
}
