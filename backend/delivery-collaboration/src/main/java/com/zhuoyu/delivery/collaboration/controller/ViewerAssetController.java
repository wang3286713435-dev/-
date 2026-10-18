package com.zhuoyu.delivery.collaboration.controller;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationLegacyViewerFeatureGate;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ViewerAssetController {

    private static final String NO_CACHE = "no-store, no-cache, max-age=0, must-revalidate";

    private final CollaborationApplicationService service;
    private final GlandarStationClient stationClient;
    private final CollaborationLegacyViewerFeatureGate viewerFeatureGate;

    @Autowired
    public ViewerAssetController(
        CollaborationApplicationService service,
        GlandarStationClient stationClient,
        CollaborationProperties properties
    ) {
        this.service = service;
        this.stationClient = stationClient;
        this.viewerFeatureGate = new CollaborationLegacyViewerFeatureGate(properties.isViewerEnabled());
    }

    public ViewerAssetController(
        CollaborationApplicationService service,
        GlandarStationClient stationClient
    ) {
        this(service, stationClient, new CollaborationProperties());
    }

    @GetMapping("/api/collaboration/viewer-assets/{handle}/model/**")
    public ResponseEntity<byte[]> modelAsset(
        @PathVariable String handle,
        @CookieValue(name = CollaborationController.VIEWER_COOKIE, required = false) String cookieValue,
        HttpServletRequest request
    ) {
        viewerFeatureGate.requireEnabled();
        var authorization = service.authorizeViewerAsset(handle, cookieValue);
        String prefix = "/api/collaboration/viewer-assets/" + handle + "/model/";
        String fileName = relativePath(request, prefix, "root.glt");
        var asset = stationClient.fetchModelOutputAsset(authorization.lightweightName(), fileName);
        return rangedResponse(asset.contentType(), asset.body(), request.getHeader(HttpHeaders.RANGE));
    }

    @GetMapping("/api/collaboration/viewer-assets/{handle}/static/**")
    public ResponseEntity<byte[]> staticAsset(
        @PathVariable String handle,
        @CookieValue(name = CollaborationController.VIEWER_COOKIE, required = false) String cookieValue,
        HttpServletRequest request
    ) {
        viewerFeatureGate.requireEnabled();
        service.authorizeViewerAsset(handle, cookieValue);
        String prefix = "/api/collaboration/viewer-assets/" + handle + "/static/";
        String relativePath = relativePath(request, prefix, "");
        var asset = stationClient.fetchStaticAsset(relativePath);
        return rangedResponse(asset.contentType(), asset.body(), request.getHeader(HttpHeaders.RANGE));
    }

    private ResponseEntity<byte[]> rangedResponse(String contentType, byte[] body, String rangeHeader) {
        MediaType mediaType = MediaType.parseMediaType(contentType);
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            long[] range = parseSingleRange(rangeHeader, body.length);
            if (range == null) {
                return response(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE, mediaType, new byte[0])
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + body.length)
                    .build();
            }
            int start = (int) range[0];
            int end = (int) range[1];
            byte[] partial = Arrays.copyOfRange(body, start, end + 1);
            return response(HttpStatus.PARTIAL_CONTENT, mediaType, partial)
                .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + body.length)
                .body(partial);
        }
        return response(HttpStatus.OK, mediaType, body).body(body);
    }

    private ResponseEntity.BodyBuilder response(HttpStatus status, MediaType mediaType, byte[] body) {
        return ResponseEntity.status(status)
            .contentType(mediaType)
            .contentLength(body.length)
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .header(HttpHeaders.CACHE_CONTROL, NO_CACHE)
            .header(HttpHeaders.PRAGMA, "no-cache")
            .header(HttpHeaders.EXPIRES, "0")
            .header("X-Content-Type-Options", "nosniff");
    }

    private String relativePath(HttpServletRequest request, String prefix, String fallback) {
        String requestUri = request.getRequestURI();
        String contextPrefix = request.getContextPath() + prefix;
        String relative = requestUri.startsWith(contextPrefix) ? requestUri.substring(contextPrefix.length()) : fallback;
        return relative.isBlank() ? fallback : URLDecoder.decode(relative, StandardCharsets.UTF_8);
    }

    private long[] parseSingleRange(String header, int length) {
        if (length <= 0) {
            return null;
        }
        try {
            String spec = header.substring("bytes=".length()).split(",", 2)[0].trim();
            String[] parts = spec.split("-", 2);
            long start;
            long end;
            if (parts[0].isBlank()) {
                long suffixLength = Long.parseLong(parts[1]);
                if (suffixLength <= 0) {
                    return null;
                }
                start = Math.max(0L, length - suffixLength);
                end = length - 1L;
            } else {
                start = Long.parseLong(parts[0]);
                end = parts.length < 2 || parts[1].isBlank() ? length - 1L : Long.parseLong(parts[1]);
            }
            if (start < 0 || end < start || start >= length) {
                return null;
            }
            return new long[] {start, Math.min(end, length - 1L)};
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
