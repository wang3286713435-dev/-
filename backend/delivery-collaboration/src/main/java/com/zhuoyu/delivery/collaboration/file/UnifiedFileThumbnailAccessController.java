package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailAccessCoordinator;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UnifiedFileThumbnailAccessController {

    private final UnifiedFileThumbnailAccessService service;

    public UnifiedFileThumbnailAccessController(UnifiedFileThumbnailAccessService service) {
        this.service = service;
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/thumbnail-tickets"
    )
    public ResponseEntity<ApiResponse<UnifiedFileDtos.ThumbnailAccessTicket>> issue(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(
            name = CollaborationController.SESSION_HEADER,
            required = false
        ) String workspaceToken
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .body(ApiResponse.success(service.issue(projectId, fileId, workspaceToken)));
    }

    @GetMapping(
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}"
            + "/thumbnail-content/{ticket}"
    )
    public ResponseEntity<Resource> open(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String ticket,
        @RequestHeader(
            name = CollaborationController.SESSION_HEADER,
            required = false
        ) String workspaceToken
    ) {
        FileThumbnailAccessCoordinator.OpenedThumbnail opened = service.open(
            projectId, fileId, ticket, workspaceToken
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
