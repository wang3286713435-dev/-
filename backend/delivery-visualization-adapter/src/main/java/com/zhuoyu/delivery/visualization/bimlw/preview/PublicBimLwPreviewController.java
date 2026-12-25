package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewComponentPage;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewComponentProperties;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PublicExchangeRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PublicViewerContext;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PublicViewerResourceCatalog;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerHttpResponse;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "delivery.bim-lw.public-viewer.enabled", havingValue = "true")
public class PublicBimLwPreviewController {

    private static final String ROOT = "/api/public/bim-lw/model-preview";

    private final BimLwPreviewShareService service;
    private BimOverlayPublicService overlayService;

    public PublicBimLwPreviewController(BimLwPreviewShareService service) {
        this.service = service;
    }

    @Autowired(required = false)
    public void setOverlayService(BimOverlayPublicService overlayService) {
        this.overlayService = overlayService;
    }

    @PostMapping(ROOT + "/shares:exchange")
    @Operation(operationId = "exchangePublicBimLwPreviewShare")
    public ResponseEntity<ApiResponse<PublicViewerContext>> exchange(
        @Valid @RequestBody PublicExchangeRequest request
    ) {
        if (overlayService != null && BimOverlayPublicService.isOverlayShareToken(request.shareToken())) {
            var overlayExchange = overlayService.tryExchangeOverlayToken(request.shareToken()).orElseThrow();
            long maxAge = Math.max(0L, Duration.between(
                Instant.now(), overlayExchange.expiresAt()
            ).toSeconds());
            ResponseCookie cookie = ResponseCookie
                .from(BimLwPreviewShareService.COOKIE_NAME, overlayExchange.sessionToken())
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ofSeconds(maxAge))
                .build();
            PublicViewerContext context = new PublicViewerContext(
                overlayExchange.overlay().name(),
                overlayExchange.overlay().storeyLabel() != null ? overlayExchange.overlay().storeyLabel() : "多专业叠图",
                overlayExchange.expiresAt(),
                ReadinessLevel.INTERACTIVE_READY,
                Set.of()
            );
            return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .header(BimLwPreviewShareService.SESSION_HEADER_NAME, overlayExchange.sessionToken())
                .body(ApiResponse.success(context));
        }
        var exchange = service.exchange(request.shareToken());
        long maxAge = Math.max(0L, Duration.between(
            Instant.now(), exchange.sessionExpiresAt()
        ).toSeconds());
        ResponseCookie cookie = ResponseCookie
            .from(BimLwPreviewShareService.COOKIE_NAME, exchange.sessionToken())
            .httpOnly(true)
            .secure(true)
            .sameSite("Lax")
            .path("/")
            .maxAge(Duration.ofSeconds(maxAge))
            .build();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, cookie.toString())
            .header(BimLwPreviewShareService.SESSION_HEADER_NAME, exchange.sessionToken())
            .body(ApiResponse.success(exchange.context()));
    }

    @GetMapping(ROOT + "/session")
    @Operation(operationId = "readPublicBimLwPreviewContext")
    public ResponseEntity<ApiResponse<PublicViewerContext>> context(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookieSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerSession
    ) {
        return noStore(service.context(effectiveSession(headerSession, cookieSession)));
    }

    @GetMapping(ROOT + "/session/resources")
    @Operation(operationId = "listPublicBimLwPreviewResources")
    public ResponseEntity<ApiResponse<PublicViewerResourceCatalog>> resources(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookieSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerSession
    ) {
        return noStore(service.resources(effectiveSession(headerSession, cookieSession)));
    }

    @GetMapping(ROOT + "/session/components")
    @Operation(operationId = "listPublicBimLwPreviewComponents")
    public ResponseEntity<ApiResponse<PreviewComponentPage>> components(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookieSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerSession,
        @RequestParam(required = false) String parentComponentRef,
        @RequestParam(required = false) String search,
        @RequestParam(defaultValue = "100") int pageSize,
        @RequestParam(required = false) String cursor
    ) {
        return noStore(service.components(
            effectiveSession(headerSession, cookieSession), parentComponentRef, search, pageSize, cursor
        ));
    }

    @GetMapping(ROOT + "/session/components/{componentRef}/properties")
    @Operation(operationId = "readPublicBimLwPreviewComponentProperties")
    public ResponseEntity<ApiResponse<PreviewComponentProperties>> properties(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookieSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerSession,
        @PathVariable String componentRef
    ) {
        return noStore(service.properties(effectiveSession(headerSession, cookieSession), componentRef));
    }

    ResponseEntity<Resource> content(
        String session,
        String resourceHandle,
        String range,
        String delivery
    ) {
        return content(session, null, resourceHandle, range, delivery);
    }

    @GetMapping(ROOT + "/session/resources/{resourceHandle}/content")
    @Operation(operationId = "readPublicBimLwPreviewResource")
    public ResponseEntity<Resource> content(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookieSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerSession,
        @PathVariable String resourceHandle,
        @RequestHeader(name = HttpHeaders.RANGE, required = false) String range,
        @RequestParam(name = "delivery", required = false) String delivery
    ) {
        String session = effectiveSession(headerSession, cookieSession);
        boolean localOnly = "local".equalsIgnoreCase(delivery);
        if (overlayService != null) {
            var overlaySession = overlayService.findActiveOverlaySession(session);
            if (overlaySession.isPresent()) {
                var access = overlaySession.get();
                if (!localOnly && (range == null || range.isBlank())) {
                    Optional<URI> redirect = overlayService.resolveOverlayCosRedirect(access, resourceHandle);
                    if (redirect.isPresent()) {
                        return ResponseEntity.status(HttpStatus.TEMPORARY_REDIRECT)
                            .location(redirect.get())
                            .cacheControl(CacheControl.noStore())
                            .header("Referrer-Policy", "no-referrer")
                            .header("X-Content-Type-Options", "nosniff")
                            .header("X-Robots-Tag", "noindex, nofollow, noarchive")
                            .build();
                    }
                }
                return BimLwV2ViewerHttpResponse.content(
                    overlayService.openOverlayResource(access, resourceHandle, range, !localOnly)
                );
            }
        }
        if (!localOnly && (range == null || range.isBlank())) {
            Optional<URI> redirect = service.resolveCosRedirect(session, resourceHandle);
            if (redirect.isPresent()) {
                return ResponseEntity.status(HttpStatus.TEMPORARY_REDIRECT)
                    .location(redirect.get())
                    .cacheControl(CacheControl.noStore())
                    .header("Referrer-Policy", "no-referrer")
                    .header("X-Content-Type-Options", "nosniff")
                    .header("X-Robots-Tag", "noindex, nofollow, noarchive")
                    .build();
            }
        }
        return BimLwV2ViewerHttpResponse.content(
            service.openResource(session, resourceHandle, range, !localOnly)
        );
    }

    @RequestMapping(
        path = ROOT + "/session/resources/{resourceHandle}/content",
        method = RequestMethod.HEAD
    )
    @Operation(operationId = "headPublicBimLwPreviewResource")
    public ResponseEntity<Void> head(
        @CookieValue(name = BimLwPreviewShareService.COOKIE_NAME, required = false)
        String cookieSession,
        @RequestHeader(name = BimLwPreviewShareService.SESSION_HEADER_NAME, required = false)
        String headerSession,
        @PathVariable String resourceHandle
    ) {
        String session = effectiveSession(headerSession, cookieSession);
        if (overlayService != null) {
            var overlaySession = overlayService.findActiveOverlaySession(session);
            if (overlaySession.isPresent()) {
                return BimLwV2ViewerHttpResponse.head(
                    overlayService.probeOverlayResource(overlaySession.get(), resourceHandle)
                );
            }
        }
        return BimLwV2ViewerHttpResponse.head(
            service.probeResource(session, resourceHandle)
        );
    }

    private static String effectiveSession(String headerSession, String cookieSession) {
        if (headerSession != null && !headerSession.isBlank()) {
            return headerSession.trim();
        }
        return cookieSession;
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
