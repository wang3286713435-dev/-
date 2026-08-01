package com.zhuoyu.delivery.core.organization.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.organization.application.OrganizationAuthorizationApplicationService;
import com.zhuoyu.delivery.core.organization.dto.OrganizationUnitAuthorizationResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/core")
public class OrganizationAuthorizationController {

    private final SecurityPrincipalAccessor principals;
    private final OrganizationAuthorizationApplicationService organizations;

    public OrganizationAuthorizationController(
        SecurityPrincipalAccessor principals,
        OrganizationAuthorizationApplicationService organizations
    ) {
        this.principals = principals;
        this.organizations = organizations;
    }

    @GetMapping("/organization-units/authorization")
    public ApiResponse<List<OrganizationUnitAuthorizationResponse>> list() {
        var principal = principals.requireCurrentPrincipal();
        return ApiResponse.success(organizations.list(principal.userId()));
    }
}
