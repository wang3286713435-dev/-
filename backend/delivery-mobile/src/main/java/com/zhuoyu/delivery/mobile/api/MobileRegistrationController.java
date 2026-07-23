package com.zhuoyu.delivery.mobile.api;

import com.zhuoyu.delivery.mobile.api.MobileDtos.CreateRegistrationRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RegistrationDto;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.registration.MobileRegistrationService;
import com.zhuoyu.delivery.mobile.security.MobileRequestGuard;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mobile/v1/registrations")
public class MobileRegistrationController {

    private final MobileFeatureGate features;
    private final MobileRegistrationService registrations;
    private final MobileRequestGuard requestGuard;

    public MobileRegistrationController(
        MobileFeatureGate features,
        MobileRegistrationService registrations,
        MobileRequestGuard requestGuard
    ) {
        this.features = features;
        this.registrations = registrations;
        this.requestGuard = requestGuard;
    }

    @PostMapping
    public ApiResponse<RegistrationDto> create(
        @Valid @RequestBody CreateRegistrationRequest request,
        HttpServletRequest servletRequest
    ) {
        features.requireRegistration();
        return ApiResponse.success(requestGuard.execute(
            MobileRequestGuard.Operation.REGISTRATION,
            MobileRequestGuard.rateKey(remoteKey(servletRequest), request.registrationToken()),
            request.registrationToken(),
            null,
            () -> registrations.create(request)
        ));
    }

    @GetMapping("/me")
    public ApiResponse<RegistrationDto> status(
        @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
        HttpServletRequest servletRequest
    ) {
        features.requireRegistration();
        return ApiResponse.success(requestGuard.execute(
            MobileRequestGuard.Operation.REGISTRATION_STATUS,
            MobileRequestGuard.rateKey(remoteKey(servletRequest), authorization),
            authorization,
            null,
            () -> registrations.findByStatusToken(statusToken(authorization))
        ));
    }

    private String statusToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new BusinessException(
                "MOBILE_REGISTRATION_STATUS_TOKEN_INVALID",
                "注册状态凭证无效",
                HttpStatus.UNAUTHORIZED
            );
        }
        return authorization.substring(7).trim();
    }

    private String remoteKey(HttpServletRequest request) {
        return request == null ? "unknown" : request.getRemoteAddr();
    }
}
