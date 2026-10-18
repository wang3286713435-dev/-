package com.zhuoyu.delivery.collaboration.webauth;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationWebAuthController {

    public static final String LOBBY_COOKIE = "ZHUOYU_COLLAB_LOBBY";
    public static final String COOKIE_PATH = "/api/collaboration";
    public static final String CSRF_HEADER = "X-CSRF-Token";

    private final CollaborationWebAuthService service;
    private final CollaborationLaunchExchangeService launchExchangeService;
    private final CollaborationProperties properties;
    private final CollaborationOriginGuard originGuard;

    public CollaborationWebAuthController(
        CollaborationWebAuthService service,
        CollaborationLaunchExchangeService launchExchangeService,
        CollaborationProperties properties,
        CollaborationOriginGuard originGuard
    ) {
        this.service = service;
        this.launchExchangeService = launchExchangeService;
        this.properties = properties;
        this.originGuard = originGuard;
    }

    @PostMapping("/api/collaboration/auth/exchange")
    public ResponseEntity<ApiResponse<CollaborationWebAuthDtos.LaunchExchangeSession>> exchange(
        @Valid @RequestBody com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ExchangeRequest request,
        @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin
    ) {
        originGuard.requireExact(origin);
        var issued = launchExchangeService.exchange(request.launchId());
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, lobbyCookie(issued.rawToken(), issued.maxAge()).toString())
            .body(ApiResponse.success(issued.session()));
    }

    @PostMapping("/api/collaboration/auth/password-login")
    public ResponseEntity<ApiResponse<CollaborationWebAuthDtos.CollaborationLoginSession>> passwordLogin(
        @Valid @RequestBody CollaborationWebAuthDtos.PasswordLoginRequest request,
        @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin
    ) {
        originGuard.requireExact(origin);
        var issued = service.passwordLogin(request.loginName(), request.password());
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, lobbyCookie(issued.rawToken(), issued.maxAge()).toString())
            .body(ApiResponse.success(issued.session()));
    }

    @PostMapping("/api/collaboration/auth/csrf:bootstrap")
    public ResponseEntity<ApiResponse<CollaborationWebAuthDtos.CsrfTokenResponse>> bootstrapCsrf(
        @CookieValue(name = LOBBY_COOKIE, required = false) String rawCookie,
        @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin
    ) {
        originGuard.requireExact(origin);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.bootstrapCsrf(rawCookie)));
    }

    @PostMapping("/api/collaboration/auth/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
        @CookieValue(name = LOBBY_COOKIE, required = false) String rawCookie,
        @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin,
        @RequestHeader(name = CSRF_HEADER, required = false) String rawCsrfToken
    ) {
        originGuard.requireExact(origin);
        service.logout(rawCookie, rawCsrfToken);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, lobbyCookie("", java.time.Duration.ZERO).toString())
            .body(ApiResponse.success());
    }

    private ResponseCookie lobbyCookie(String value, java.time.Duration maxAge) {
        return ResponseCookie.from(LOBBY_COOKIE, value)
            .httpOnly(true)
            .secure(properties.isViewerCookieSecure())
            .sameSite("Lax")
            .path(COOKIE_PATH)
            .maxAge(maxAge)
            .build();
    }
}
