package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * LEGACY_V1_DEPRECATED: Legacy flat file list endpoint retained only for backward compatibility.
 * New callers must use {@code /api/collaboration/projects/{projectId}/files-v2/**}.
 */
@Deprecated
@RestController
public class CollaborationFileController {

    private final CollaborationFileService service;

    public CollaborationFileController(CollaborationFileService service) {
        this.service = service;
    }

    @Deprecated
    @Operation(deprecated = true)
    @GetMapping("/api/collaboration/projects/{projectId}/files")
    public ResponseEntity<ApiResponse<List<FileDtos.CollaborationFileSummary>>> listFiles(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.listFiles(projectId, workspaceToken)));
    }
}
