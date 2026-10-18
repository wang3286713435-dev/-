package com.zhuoyu.delivery.mobile.api;

import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileSessionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.PasswordLoginRequest;
import com.zhuoyu.delivery.mobile.auth.MobilePasswordAuthService;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mobile/v1/auth")
public class MobilePasswordAuthController {

    private final MobileFeatureGate features;
    private final MobilePasswordAuthService authentication;

    public MobilePasswordAuthController(
        MobileFeatureGate features,
        MobilePasswordAuthService authentication
    ) {
        this.features = features;
        this.authentication = authentication;
    }

    @PostMapping("/password-login")
    public ApiResponse<MobileSessionDto> login(
        @Valid @RequestBody PasswordLoginRequest request,
        HttpServletRequest servletRequest
    ) {
        features.requireMobile();
        return ApiResponse.success(authentication.login(request, remoteKey(servletRequest)));
    }

    private String remoteKey(HttpServletRequest request) {
        return request == null ? "unknown" : request.getRemoteAddr();
    }
}
