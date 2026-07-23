package com.zhuoyu.delivery.mobile.api;

import com.zhuoyu.delivery.mobile.api.MobileDtos.LogoutMobileSessionRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileSessionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RefreshMobileSessionRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.WechatExchangeRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.WechatExchangeResponse;
import com.zhuoyu.delivery.mobile.auth.MobileIdentityService;
import com.zhuoyu.delivery.mobile.auth.MobileSessionService;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.mobile.security.MobileRequestGuard;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mobile/v1/auth")
public class MobileAuthController {

    private final MobileFeatureGate features;
    private final MobileIdentityService identities;
    private final MobileSessionService sessions;
    private final MobilePrincipalAccessor principals;
    private final MobileRequestGuard requestGuard;

    public MobileAuthController(
        MobileFeatureGate features,
        MobileIdentityService identities,
        MobileSessionService sessions,
        MobilePrincipalAccessor principals,
        MobileRequestGuard requestGuard
    ) {
        this.features = features;
        this.identities = identities;
        this.sessions = sessions;
        this.principals = principals;
        this.requestGuard = requestGuard;
    }

    @PostMapping("/wechat/exchange")
    public ApiResponse<WechatExchangeResponse> exchange(
        @Valid @RequestBody WechatExchangeRequest request,
        HttpServletRequest servletRequest
    ) {
        features.requireMobile();
        return ApiResponse.success(requestGuard.execute(
            MobileRequestGuard.Operation.WECHAT_EXCHANGE,
            MobileRequestGuard.rateKey(remoteKey(servletRequest), request.device().deviceId()),
            request.code(),
            null,
            () -> identities.exchange(request)
        ));
    }

    @PostMapping("/refresh")
    public ApiResponse<MobileSessionDto> refresh(
        @Valid @RequestBody RefreshMobileSessionRequest request,
        HttpServletRequest servletRequest
    ) {
        features.requireMobile();
        return ApiResponse.success(requestGuard.execute(
            MobileRequestGuard.Operation.REFRESH,
            MobileRequestGuard.rateKey(remoteKey(servletRequest), request.deviceId()),
            request.refreshToken(),
            null,
            () -> sessions.refresh(request.refreshToken(), request.deviceId())
        ));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@RequestBody(required = false) LogoutMobileSessionRequest request) {
        features.requireMobile();
        var current = principals.requireCurrent();
        String deviceId = request == null || request.deviceId() == null
            ? current.session().deviceId()
            : request.deviceId();
        sessions.revokeDevice(current.principal().userId(), deviceId);
        return ApiResponse.success();
    }

    private String remoteKey(HttpServletRequest request) {
        return request == null ? "unknown" : request.getRemoteAddr();
    }
}
