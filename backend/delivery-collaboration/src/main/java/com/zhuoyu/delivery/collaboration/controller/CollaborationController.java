package com.zhuoyu.delivery.collaboration.controller;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ProjectContextResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerBootstrapResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ViewerSessionRequest;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationLegacyViewerFeatureGate;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationController {

    public static final String SESSION_HEADER = "X-Collaboration-Session";
    public static final String VIEWER_COOKIE = "ZHUOYU_COLLAB_VIEWER";

    private final CollaborationApplicationService service;
    private final CollaborationProperties properties;
    private final CollaborationLegacyViewerFeatureGate viewerFeatureGate;

    public CollaborationController(CollaborationApplicationService service, CollaborationProperties properties) {
        this.service = service;
        this.properties = properties;
        this.viewerFeatureGate = new CollaborationLegacyViewerFeatureGate(properties.isViewerEnabled());
    }

    @PostMapping("/api/core/projects/{projectId}/collaboration-launch-tickets")
    public ResponseEntity<ApiResponse<LaunchResponse>> createLaunchTicket(
        @PathVariable Long projectId,
        @Valid @RequestBody LaunchRequest request
    ) {
        return noStore(ApiResponse.success(service.createLaunchTicket(projectId, request)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/context")
    public ResponseEntity<ApiResponse<ProjectContextResponse>> context(
        @PathVariable Long projectId,
        @RequestHeader(name = SESSION_HEADER, required = false) String sessionToken
    ) {
        return noStore(ApiResponse.success(service.requireContext(projectId, sessionToken)));
    }

    /**
     * LEGACY_V1_DEPRECATED: Legacy viewer session bootstrap endpoint retained for backward compatibility.
     * New callers must use {@code /api/collaboration/projects/{projectId}/bim-lw/models/{modelId}/revisions/{revisionId}/viewer-launches}
     * and {@code /api/collaboration/projects/{projectId}/bim-lw/viewer-launches:exchange}.
     */
    @Deprecated
    @Operation(deprecated = true)
    @PostMapping("/api/collaboration/projects/{projectId}/viewer-sessions")
    public ResponseEntity<ApiResponse<ViewerBootstrapResponse>> createViewerSession(
        @PathVariable Long projectId,
        @RequestHeader(name = SESSION_HEADER, required = false) String sessionToken,
        @Valid @RequestBody ViewerSessionRequest request
    ) {
        viewerFeatureGate.requireEnabled();
        var grant = service.createViewerSession(projectId, sessionToken, request);
        ResponseCookie cookie = ResponseCookie.from(VIEWER_COOKIE, grant.cookieValue())
            .httpOnly(true)
            .secure(properties.isViewerCookieSecure())
            .sameSite("Lax")
            .path(grant.cookiePath())
            .maxAge(grant.maxAge())
            .build();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, cookie.toString())
            .body(ApiResponse.success(grant.bootstrap()));
    }

    private <T> ResponseEntity<ApiResponse<T>> noStore(ApiResponse<T> body) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(body);
    }
}
