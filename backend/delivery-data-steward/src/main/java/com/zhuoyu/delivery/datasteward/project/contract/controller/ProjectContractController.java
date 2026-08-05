package com.zhuoyu.delivery.datasteward.project.contract.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractApplicationService;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractVersionConflictException;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractProfileResponse;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractUpdateRequest;
import com.zhuoyu.delivery.shared.api.ApiResponse;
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
    public ApiResponse<ProjectContractProfileResponse> get(@PathVariable Long projectId) {
        return ApiResponse.success(contracts.getContract(currentUserId(), projectId));
    }

    @PutMapping
    public ApiResponse<ProjectContractProfileResponse> update(
        @PathVariable Long projectId,
        @RequestBody ProjectContractUpdateRequest request
    ) {
        return ApiResponse.success(contracts.updateContract(currentUserId(), projectId, request));
    }

    @ExceptionHandler(ProjectContractVersionConflictException.class)
    public ResponseEntity<ApiResponse<ProjectContractProfileResponse>> handleVersionConflict(
        ProjectContractVersionConflictException exception
    ) {
        return ResponseEntity.status(exception.getStatus()).body(ApiResponse.error(
            exception.getCode(),
            exception.getMessage(),
            exception.latestContract()
        ));
    }

    private Long currentUserId() {
        return principals.requireCurrentPrincipal().userId();
    }
}
