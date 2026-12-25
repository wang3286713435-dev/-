package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PublicExchangeRequest;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.OverlayMemberDto;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.UpdateMemberAlignmentRequest;
import jakarta.validation.Valid;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareService.PublicViewerManifest;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.AuthorizeRequest;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.CreateViewpointOutcome;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.CreateViewpointRequest;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.HandoffRequest;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.IssuedReviewLogin;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.LoginRequest;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.ReviewAuthorization;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.ReviewRecordDto;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.ReviewSessionState;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.ViewpointListResponse;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "delivery.bim-lw.public-viewer.enabled", havingValue = "true")
public class PublicBimLwPreviewReviewController {

    private static final String ROOT = "/api/public/bim-lw/model-preview/session";

    private final BimLwPreviewShareService shareService;
    private final PublicBimLwPreviewReviewService reviewService;
    private BimOverlayPublicService overlayService;

    public PublicBimLwPreviewReviewController(
        BimLwPreviewShareService shareService,
        PublicBimLwPreviewReviewService reviewService
    ) {
        this.shareService = shareService;
        this.reviewService = reviewService;
    }

    @Autowired(required = false)
    public void setOverlayService(BimOverlayPublicService overlayService) {
        this.overlayService = overlayService;
    }

    @PostMapping(ROOT + "/bootstrap")
    public ResponseEntity<ApiResponse<PublicPreviewBootstrapResponse>> bootstrap(
        @Valid @RequestBody PublicExchangeRequest request
    ) {
        if (overlayService != null && BimOverlayPublicService.isOverlayShareToken(request.shareToken())) {
            var overlayExchange = overlayService.tryExchangeOverlayToken(request.shareToken()).orElseThrow();
            var overlayAccess = overlayService.findActiveOverlaySession(overlayExchange.sessionToken()).orElseThrow();
            var manifest = overlayService.buildPublicManifest(overlayAccess);
            return bootstrapResponse(overlayExchange.sessionToken(), overlayExchange.expiresAt(), manifest);
        }
        var exchange = shareService.exchange(request.shareToken());
        var manifest = shareService.manifest(exchange.sessionToken());
        return bootstrapResponse(exchange.sessionToken(), exchange.sessionExpiresAt(), manifest);
    }

    @GetMapping(ROOT + "/manifest")
    public ResponseEntity<ApiResponse<?>> manifest(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession
    ) {
        String previewSession = effectivePreviewSession(headerPreviewSession, cookiePreviewSession);
        if (overlayService != null) {
            var overlayAccess = overlayService.findActiveOverlaySession(previewSession);
            if (overlayAccess.isPresent()) {
                return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ApiResponse.success(overlayService.buildPublicManifest(overlayAccess.get())));
            }
        }
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(shareService.manifest(previewSession)));
    }

    @PatchMapping(ROOT + "/overlay/members/{memberKey}/alignment")
    public ResponseEntity<ApiResponse<OverlayMemberDto>> saveOverlayAlignment(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession,
        @PathVariable String memberKey,
        @RequestBody UpdateMemberAlignmentRequest request
    ) {
        String previewSession = effectivePreviewSession(headerPreviewSession, cookiePreviewSession);
        var user = reviewService.requireAuthenticatedSessionForOverlay(reviewSession);
        if (overlayService == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        String label = (user.displayName() != null && !user.displayName().isBlank())
            ? user.displayName()
            : user.username();
        return noStore(overlayService.saveAlignmentFromPublicSession(
            previewSession, memberKey, label, user.accountSource(), request
        ));
    }

    @GetMapping(ROOT + "/review/session")
    public ResponseEntity<ApiResponse<ReviewSessionState>> reviewSession(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession
    ) {
        return noStore(reviewService.currentSession(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession), reviewSession
        ));
    }

    @PostMapping(ROOT + "/review/login")
    public ResponseEntity<ApiResponse<ReviewSessionState>> login(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession,
        @RequestBody LoginRequest request
    ) {
        IssuedReviewLogin issued = reviewService.login(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession),
            reviewSession,
            request == null ? null : request.username(),
            request == null ? null : request.password()
        );
        long maxAge = Math.max(0L, Duration.between(Instant.now(), issued.expiresAt()).toSeconds());
        ResponseCookie cookie = ResponseCookie
            .from(PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, issued.sessionToken())
            .httpOnly(true)
            .secure(true)
            .sameSite("Lax")
            .path("/")
            .maxAge(Duration.ofSeconds(maxAge))
            .build();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, cookie.toString())
            .body(ApiResponse.success(issued.state()));
    }

    @PostMapping(ROOT + "/review/handoff")
    public ResponseEntity<ApiResponse<ReviewSessionState>> handoff(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession,
        @RequestBody HandoffRequest request
    ) {
        IssuedReviewLogin issued = reviewService.consumeCollabHandoff(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession),
            reviewSession,
            request == null ? null : request.handoffToken()
        );
        long maxAge = Math.max(0L, Duration.between(Instant.now(), issued.expiresAt()).toSeconds());
        ResponseCookie cookie = ResponseCookie
            .from(PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, issued.sessionToken())
            .httpOnly(true)
            .secure(true)
            .sameSite("Lax")
            .path("/")
            .maxAge(Duration.ofSeconds(maxAge))
            .build();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, cookie.toString())
            .body(ApiResponse.success(issued.state()));
    }

    @PostMapping(ROOT + "/review/logout")
    public ResponseEntity<ApiResponse<ReviewSessionState>> logout(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession
    ) {
        ReviewSessionState state = reviewService.logout(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession), reviewSession
        );
        ResponseCookie clearCookie = ResponseCookie
            .from(PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, "")
            .httpOnly(true)
            .secure(true)
            .sameSite("Lax")
            .path("/")
            .maxAge(Duration.ZERO)
            .build();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, clearCookie.toString())
            .body(ApiResponse.success(state));
    }

    @PostMapping(ROOT + "/review/authorize")
    public ResponseEntity<ApiResponse<ReviewAuthorization>> authorize(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession,
        @RequestBody AuthorizeRequest request
    ) {
        return noStore(reviewService.authorize(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession),
            reviewSession,
            request == null ? null : request.binding()
        ));
    }

    @GetMapping(ROOT + "/review/viewpoints")
    public ResponseEntity<ApiResponse<ViewpointListResponse>> listViewpoints(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession,
        @RequestParam String bindingDigest,
        @RequestParam(defaultValue = "false") boolean includeDeleted,
        @RequestParam(defaultValue = "0") int offset,
        @RequestParam(defaultValue = "5") int limit
    ) {
        return noStore(reviewService.listViewpoints(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession),
            reviewSession, bindingDigest, includeDeleted, offset, limit
        ));
    }

    @GetMapping(ROOT + "/review/viewpoints/{id}")
    public ResponseEntity<ApiResponse<ReviewRecordDto>> getViewpoint(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession,
        @PathVariable String id
    ) {
        return noStore(reviewService.getViewpoint(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession), reviewSession, id
        ));
    }

    @PostMapping(ROOT + "/review/viewpoints")
    public ResponseEntity<ApiResponse<ReviewRecordDto>> createViewpoint(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession,
        @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody CreateViewpointRequest request
    ) {
        CreateViewpointOutcome outcome = reviewService.createViewpoint(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession),
            reviewSession, request, idempotencyKey
        );
        return ResponseEntity.status(outcome.created() ? HttpStatus.CREATED : HttpStatus.OK)
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(outcome.record()));
    }

    @DeleteMapping(ROOT + "/review/viewpoints/{id}")
    public ResponseEntity<ApiResponse<ReviewRecordDto>> deleteViewpoint(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookiePreviewSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerPreviewSession,
        @CookieValue(name = PublicBimLwPreviewReviewService.REVIEW_COOKIE_NAME, required = false)
        String reviewSession,
        @PathVariable String id,
        @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch
    ) {
        return noStore(reviewService.deleteViewpoint(
            effectivePreviewSession(headerPreviewSession, cookiePreviewSession), reviewSession, id, ifMatch
        ));
    }

    private static ResponseEntity<ApiResponse<PublicPreviewBootstrapResponse>> bootstrapResponse(
        String sessionToken,
        Instant expiresAt,
        Object manifest
    ) {
        long maxAge = Math.max(0L, Duration.between(Instant.now(), expiresAt).toSeconds());
        ResponseCookie cookie = ResponseCookie
            .from(BimLwPreviewShareService.COOKIE_NAME, sessionToken)
            .httpOnly(true)
            .secure(true)
            .sameSite("Lax")
            .path("/")
            .maxAge(Duration.ofSeconds(maxAge))
            .build();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, cookie.toString())
            .header(BimLwPreviewShareService.SESSION_HEADER_NAME, sessionToken)
            .body(ApiResponse.success(new PublicPreviewBootstrapResponse(sessionToken, manifest)));
    }

    private static String effectivePreviewSession(String headerSession, String cookieSession) {
        if (headerSession != null && !headerSession.isBlank()) {
            return headerSession.trim();
        }
        return cookieSession;
    }

    public record PublicPreviewBootstrapResponse(
        String sessionToken,
        Object manifest
    ) {
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
