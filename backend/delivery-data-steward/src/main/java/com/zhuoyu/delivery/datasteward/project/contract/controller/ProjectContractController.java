package com.zhuoyu.delivery.datasteward.project.contract.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractApplicationService;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractVersionConflictException;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractUpdateRequest;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward/projects/{projectId}/contract-profile")
public class ProjectContractController {

    private final SecurityPrincipalAccessor principals;
    private final ProjectContractApplicationService contracts;

    public ProjectContractController(
        SecurityPrincipalAccessor principals,
        ProjectContractApplicationService contracts
    ) {
        this.principals = principals;
        this.contracts = contracts;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<ProjectContractProfile>> get(@PathVariable Long projectId) {
        return contractResponse(contracts.getContract(currentUserId(), projectId));
    }

    @PutMapping
    public ResponseEntity<ApiResponse<ProjectContractProfile>> update(
        @PathVariable Long projectId,
        @RequestBody ProjectContractUpdateRequest request
    ) {
        return contractResponse(contracts.updateContract(currentUserId(), projectId, request));
    }

    @ExceptionHandler(ProjectContractVersionConflictException.class)
    public ResponseEntity<ApiResponse<ProjectContractProfile>> handleVersionConflict(
        ProjectContractVersionConflictException exception
    ) {
        return ResponseEntity.status(exception.getStatus())
            .cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.error(
                exception.getCode(),
                exception.getMessage(),
                exception.latestContract()
            ));
    }

    private static ResponseEntity<ApiResponse<ProjectContractProfile>> contractResponse(
        ProjectContractProfile profile
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.success(profile));
    }

    private Long currentUserId() {
        return principals.requireCurrentPrincipal().userId();
    }
}
