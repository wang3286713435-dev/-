package com.zhuoyu.delivery.mobile.api;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.mobile.api.MobileDtos.ApproveEmployeeRegistrationRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.CursorPage;
import com.zhuoyu.delivery.mobile.api.MobileDtos.EmployeeRegistrationApprovalOptionsDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.EmployeeRegistrationDecisionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.EmployeeRegistrationSummaryDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RejectEmployeeRegistrationRequest;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.registration.MobileRegistrationAdminService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/core/employee-registrations")
public class EmployeeRegistrationAdminController {

    private final MobileFeatureGate features;
    private final SecurityPrincipalAccessor principals;
    private final MobileRegistrationAdminService registrations;

    public EmployeeRegistrationAdminController(
        MobileFeatureGate features,
        SecurityPrincipalAccessor principals,
        MobileRegistrationAdminService registrations
    ) {
        this.features = features;
        this.principals = principals;
        this.registrations = registrations;
    }

    @GetMapping
    public ApiResponse<CursorPage<EmployeeRegistrationSummaryDto>> list(
        @RequestParam(defaultValue = "PENDING") String state,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "50") int limit
    ) {
        features.requireRegistration();
        var principal = principals.requireCurrentPrincipal();
        return ApiResponse.success(registrations.list(principal.userId(), state, afterCursor, limit));
    }

    @GetMapping("/approval-options")
    public ApiResponse<EmployeeRegistrationApprovalOptionsDto> options() {
        features.requireRegistration();
        var principal = principals.requireCurrentPrincipal();
        return ApiResponse.success(registrations.options(principal.userId()));
    }

    @PostMapping("/{registrationId}:approve")
    public ApiResponse<EmployeeRegistrationDecisionDto> approve(
        @PathVariable Long registrationId,
        @Valid @RequestBody ApproveEmployeeRegistrationRequest request
    ) {
        features.requireRegistration();
        var principal = principals.requireCurrentPrincipal();
        return ApiResponse.success(registrations.approve(principal.userId(), registrationId, request));
    }

    @PostMapping("/{registrationId}:reject")
    public ApiResponse<EmployeeRegistrationDecisionDto> reject(
        @PathVariable Long registrationId,
        @Valid @RequestBody RejectEmployeeRegistrationRequest request
    ) {
        features.requireRegistration();
        var principal = principals.requireCurrentPrincipal();
        return ApiResponse.success(registrations.reject(principal.userId(), registrationId, request.reason()));
    }
}
