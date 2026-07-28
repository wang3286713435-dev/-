package com.zhuoyu.delivery.visualization.controller;

import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.visualization.share.ModelShareApplicationService;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.ExchangeShareRequest;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.PublicViewerSessionResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/public")
public class PublicModelShareController {

    private final ModelShareApplicationService shares;

    public PublicModelShareController(ModelShareApplicationService shares) {
        this.shares = shares;
    }

    @PostMapping("/model-shares/{publicId}:exchange")
    public ApiResponse<PublicViewerSessionResponse> exchange(
        @PathVariable String publicId,
        @Valid @RequestBody ExchangeShareRequest request,
        HttpServletRequest servletRequest
    ) {
        return ApiResponse.success(shares.exchange(
            publicId, request.secret(), servletRequest.getRemoteAddr()));
    }

    @PostMapping("/model-share-sessions/{sessionId}:refresh")
    public ApiResponse<PublicViewerSessionResponse> refresh(
        @PathVariable String sessionId,
        HttpServletRequest servletRequest
    ) {
        return ApiResponse.success(shares.refresh(sessionId, servletRequest.getRemoteAddr()));
    }

    @GetMapping("/model-share-assets/{sessionId}/**")
    public ResponseEntity<Resource> asset(
        @PathVariable String sessionId,
        HttpServletRequest request
    ) {
        String prefix = request.getContextPath()
            + "/api/public/model-share-assets/" + sessionId + "/";
        String requestUri = request.getRequestURI();
        String encodedPath = requestUri.startsWith(prefix) ? requestUri.substring(prefix.length()) : "";
        String assetPath = URLDecoder.decode(encodedPath, StandardCharsets.UTF_8);
        var content = shares.openAsset(
            sessionId, assetPath, request.getHeader(HttpHeaders.RANGE), request.getRemoteAddr());
        ContentDisposition disposition = ContentDisposition.inline()
            .filename(content.fileName(), StandardCharsets.UTF_8)
            .build();
        ResponseEntity.BodyBuilder response = ResponseEntity
            .status(content.partial() ? HttpStatus.PARTIAL_CONTENT : HttpStatus.OK)
            .contentType(MediaType.parseMediaType(content.contentType()))
            .contentLength(content.contentLength())
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
            .header("X-Content-Type-Options", "nosniff")
            .header("Referrer-Policy", "no-referrer");
        if (content.partial()) {
            response.header(HttpHeaders.CONTENT_RANGE,
                "bytes " + content.offset() + "-"
                    + (content.offset() + content.contentLength() - 1)
                    + "/" + content.totalLength());
        }
        return response.body(content.resource());
    }
}
