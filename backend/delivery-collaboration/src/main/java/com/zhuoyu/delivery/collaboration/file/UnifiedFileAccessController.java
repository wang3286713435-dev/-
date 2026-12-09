package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.security.CollaborationAssetShareFeatureGate;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UnifiedFileAccessController {

    private final UnifiedFileAccessService service;
    private final CollaborationAssetShareFeatureGate featureGate;

    public UnifiedFileAccessController(
        UnifiedFileAccessService service,
        CollaborationProperties properties
    ) {
        this.service = service;
        this.featureGate = new CollaborationAssetShareFeatureGate(
            properties.isAssetShareEnabled()
        );
    }

    @PostMapping("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/preview-tickets")
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> previewCurrent(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        return response(service.issueCurrent(
            projectId,
            fileId,
            FileAction.PREVIEW,
            workspaceToken
        ));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/download-tickets")
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> downloadCurrent(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        return response(service.issueCurrent(
            projectId,
            fileId,
            FileAction.DOWNLOAD,
            workspaceToken
        ));
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}"
            + "/revisions/{revisionId}/preview-tickets"
    )
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> previewRevision(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        return response(service.issueRevision(
            projectId,
            fileId,
            revisionId,
            FileAction.PREVIEW,
            workspaceToken
        ));
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}"
            + "/revisions/{revisionId}/download-tickets"
    )
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> downloadRevision(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        return response(service.issueRevision(
            projectId,
            fileId,
            revisionId,
            FileAction.DOWNLOAD,
            workspaceToken
        ));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tasks:retry")
    @Operation(operationId = "retryCollaborationRevisionOfficePreview")
    public ResponseEntity<ApiResponse<Void>> retryOfficePreview(@PathVariable Long projectId,@PathVariable String fileId,
        @PathVariable String revisionId,
        @RequestHeader(name=CollaborationController.SESSION_HEADER,required=false) String workspaceToken) {
        featureGate.requireEnabled();
        service.retryOfficePreview(projectId,fileId,revisionId,workspaceToken);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(ApiResponse.success(null));
    }

    private static ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> response(
        UnifiedFileDtos.FileAccessTicket ticket
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .body(ApiResponse.success(ticket));
    }
}
