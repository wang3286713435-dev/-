package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UnifiedFileQueryController {

    private final UnifiedFileQueryService service;

    public UnifiedFileQueryController(UnifiedFileQueryService service) {
        this.service = service;
    }

    @GetMapping("/api/collaboration/projects/{projectId}/files-v2/root")
    public ResponseEntity<ApiResponse<UnifiedFileDtos.BrowserPage>> root(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestParam(defaultValue = "50") int limit,
        @RequestParam(required = false) String cursor
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.root(projectId, workspaceToken, limit, cursor)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/files-v2/directories/{directoryId}/entries")
    public ResponseEntity<ApiResponse<UnifiedFileDtos.BrowserPage>> entries(
        @PathVariable Long projectId,
        @PathVariable String directoryId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestParam(defaultValue = "50") int limit,
        @RequestParam(required = false) String cursor
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(
                service.entries(projectId, workspaceToken, directoryId, limit, cursor)
            ));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/files-v2/search")
    public ResponseEntity<ApiResponse<UnifiedFileDtos.BrowserPage>> search(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestParam("q") String query,
        @RequestParam(defaultValue = "PROJECT") FileSearchScope scope,
        @RequestParam(required = false) String directoryId,
        @RequestParam(defaultValue = "50") int limit,
        @RequestParam(required = false) String cursor
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.search(
                projectId,
                workspaceToken,
                query,
                scope,
                directoryId,
                limit,
                cursor
            )));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}")
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileDetail>> detail(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.detail(projectId, workspaceToken, fileId)));
    }
}
