package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailAccessCoordinator;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MobileUnifiedFileThumbnailAccessController {

    private final MobileUnifiedFileThumbnailAccessService service;
    private final MobilePrincipalAccessor principals;

    public MobileUnifiedFileThumbnailAccessController(
        MobileUnifiedFileThumbnailAccessService service,
        MobilePrincipalAccessor principals
    ) {
        this.service = service;
        this.principals = principals;
    }

    @PostMapping(MobileUnifiedFileRoutes.THUMBNAIL_TICKET)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.ThumbnailAccessTicket>> issue(
        @PathVariable Long projectId,
        @PathVariable String fileId
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .body(ApiResponse.success(
                service.issue(principals.requireCurrent(), projectId, fileId)
            ));
    }

    @GetMapping(MobileUnifiedFileRoutes.THUMBNAIL_CONTENT)
    public ResponseEntity<Resource> open(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String ticket
    ) {
        FileThumbnailAccessCoordinator.OpenedThumbnail opened = service.open(
            principals.requireCurrent(), projectId, fileId, ticket
        );
        return ResponseEntity.ok()
            .headers(contentHeaders(opened))
            .contentType(MediaType.parseMediaType(opened.contentType()))
            .contentLength(opened.contentLength())
            .body(opened.resource());
    }

    private static HttpHeaders contentHeaders(
        FileThumbnailAccessCoordinator.OpenedThumbnail opened
    ) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.inline()
                .filename(opened.fileName(), StandardCharsets.UTF_8)
                .build()
                .toString()
        );
        headers.set(HttpHeaders.CACHE_CONTROL, "private, no-store, max-age=0");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Cross-Origin-Resource-Policy", "same-origin");
        return headers;
    }
}
