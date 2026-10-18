package com.zhuoyu.delivery.core.user.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.user.application.EmployeeAuthorizationAdministrationApplicationService;
import com.zhuoyu.delivery.core.user.dto.EmployeeAuthorizationExceptionsResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/core")
public class AuthorizationAdministrationController {

    private final SecurityPrincipalAccessor principals;
    private final EmployeeAuthorizationAdministrationApplicationService authorization;

    public AuthorizationAdministrationController(
        SecurityPrincipalAccessor principals,
        EmployeeAuthorizationAdministrationApplicationService authorization
    ) {
        this.principals = principals;
        this.authorization = authorization;
    }

    @GetMapping("/users/{userId}/authorization-exceptions")
    public ApiResponse<EmployeeAuthorizationExceptionsResponse> getExceptions(
        @PathVariable Long userId
    ) {
        var principal = principals.requireCurrentPrincipal();
        return ApiResponse.success(authorization.getExceptions(principal.userId(), userId));
    }
}
