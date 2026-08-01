package com.zhuoyu.delivery.core.user.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.user.application.AuthorizationChangeApplicationService;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeCommitRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangePreviewRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangePreviewResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeeDetailResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/core")
public class AuthorizationChangeController {

    private final SecurityPrincipalAccessor principals;
    private final AuthorizationChangeApplicationService authorizationChanges;

    public AuthorizationChangeController(
        SecurityPrincipalAccessor principals,
        AuthorizationChangeApplicationService authorizationChanges
    ) {
        this.principals = principals;
        this.authorizationChanges = authorizationChanges;
    }

    @PostMapping("/authorization-changes:preview")
    public ApiResponse<AuthorizationChangePreviewResponse> preview(
        @Valid @RequestBody AuthorizationChangePreviewRequest request
    ) {
        var principal = principals.requireCurrentPrincipal();
        return ApiResponse.success(authorizationChanges.preview(principal.userId(), request));
    }

    @PostMapping("/authorization-changes:commit")
    public ApiResponse<EmployeeDetailResponse> commit(
        @Valid @RequestBody AuthorizationChangeCommitRequest request
    ) {
        var principal = principals.requireCurrentPrincipal();
        return ApiResponse.success(authorizationChanges.commit(principal.userId(), request));
    }
}
