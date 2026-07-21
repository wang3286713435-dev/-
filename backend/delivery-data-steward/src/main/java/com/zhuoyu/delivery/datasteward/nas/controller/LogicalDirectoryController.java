package com.zhuoyu.delivery.datasteward.nas.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.nas.application.ControlledNasApplicationService;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.LogicalDirectoryCreateRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.LogicalDirectoryResponse;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.LogicalDirectoryUpdateRequest;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward/projects/{projectId}/logical-directories")
public class LogicalDirectoryController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final ControlledNasApplicationService applicationService;

    public LogicalDirectoryController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        ControlledNasApplicationService applicationService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.applicationService = applicationService;
    }

    @GetMapping
    public ApiResponse<List<LogicalDirectoryResponse>> list(@PathVariable Long projectId) {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(applicationService.listLogicalDirectories(principal.userId(), projectId));
    }

    @PostMapping
    public ApiResponse<LogicalDirectoryResponse> create(
        @PathVariable Long projectId,
        @Valid @RequestBody LogicalDirectoryCreateRequest request
    ) {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(applicationService.createLogicalDirectory(
            principal.userId(), projectId, request));
    }

    @PatchMapping("/{directoryId}")
    public ApiResponse<LogicalDirectoryResponse> update(
        @PathVariable Long projectId,
        @PathVariable Long directoryId,
        @Valid @RequestBody LogicalDirectoryUpdateRequest request
    ) {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(applicationService.updateLogicalDirectory(
            principal.userId(), projectId, directoryId, request));
    }
}
