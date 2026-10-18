package com.zhuoyu.delivery.mobile.api;

import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.profile.MobileEmployeeProfileService;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mobile/v1")
public class MobileEmployeeProfileController {

    private final MobileFeatureGate features;
    private final MobilePrincipalAccessor principals;
    private final MobileEmployeeProfileService profiles;

    public MobileEmployeeProfileController(
        MobileFeatureGate features,
        MobilePrincipalAccessor principals,
        MobileEmployeeProfileService profiles
    ) {
        this.features = features;
        this.principals = principals;
        this.profiles = profiles;
    }

    @GetMapping("/me")
    public ApiResponse<MobileDtos.EmployeeProfileDto> me() {
        features.requireMobile();
        var current = principals.requireCurrent();
        return ApiResponse.success(profiles.get(
            current.principal().userId(),
            current.principal().currentProjectId()
        ));
    }
}
