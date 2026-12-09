package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationRelatedFilesController {

    private static final String BASE =
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files";

    private final CollaborationRelatedFilesService service;

    public CollaborationRelatedFilesController(CollaborationRelatedFilesService service) {
        this.service = service;
    }

    @GetMapping(BASE)
    @Operation(operationId = "listCollaborationRelatedFiles")
    public ResponseEntity<ApiResponse<RelatedFilesGateway.RelatedFilesPage>> list(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @RequestParam(required = false) String cursor,
        @RequestParam(defaultValue = "20") int limit
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(
                service.list(projectId, workspaceToken, fileId, limit, cursor)
            ));
    }

    @PostMapping(BASE + "/{relatedFileId}/add")
    @Operation(operationId = "addCollaborationRelatedFile")
    public ResponseEntity<ApiResponse<Void>> add(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String relatedFileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        service.add(projectId, workspaceToken, fileId, relatedFileId);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(null));
    }

    @PostMapping(BASE + "/{relatedFileId}/remove")
    @Operation(operationId = "removeCollaborationRelatedFile")
    public ResponseEntity<ApiResponse<Void>> remove(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String relatedFileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        service.remove(projectId, workspaceToken, fileId, relatedFileId);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(null));
    }
}
