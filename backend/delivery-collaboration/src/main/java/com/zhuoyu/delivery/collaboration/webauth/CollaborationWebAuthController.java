package com.zhuoyu.delivery.collaboration.webauth;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationWebAuthController {

    public static final String LOBBY_COOKIE = "ZHUOYU_COLLAB_LOBBY";
    public static final String COOKIE_PATH = "/api/collaboration";

    private final CollaborationWebAuthService service;
    private final CollaborationProperties properties;

    public CollaborationWebAuthController(
        CollaborationWebAuthService service,
        CollaborationProperties properties
    ) {
        this.service = service;
        this.properties = properties;
    }

    @PostMapping("/api/collaboration/auth/password-login")
    public ResponseEntity<ApiResponse<CollaborationWebAuthDtos.CollaborationLoginSession>> passwordLogin(
        @Valid @RequestBody CollaborationWebAuthDtos.PasswordLoginRequest request
    ) {
        var issued = service.passwordLogin(request.loginName(), request.password());
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, lobbyCookie(issued.rawToken(), issued.maxAge()).toString())
            .body(ApiResponse.success(issued.session()));
    }

    @PostMapping("/api/collaboration/auth/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
        @CookieValue(name = LOBBY_COOKIE, required = false) String rawCookie
    ) {
        service.logout(rawCookie);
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
