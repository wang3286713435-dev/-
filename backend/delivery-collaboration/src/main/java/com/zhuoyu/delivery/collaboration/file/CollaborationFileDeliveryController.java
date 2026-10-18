package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationFileDeliveryController {

    private final CollaborationFileDeliveryService service;

    public CollaborationFileDeliveryController(CollaborationFileDeliveryService service) {
        this.service = service;
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}"
            + "/delivery-download-sessions"
    )
    public ResponseEntity<ApiResponse<FileDeliveryDtos.AuthenticatedDownloadSession>> download(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
            ApiResponse.success(service.createDownloadSession(
                projectId, fileId, workspaceToken, idempotencyKey
            ))
        );
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}"
            + "/download-decisions"
    )
    public ResponseEntity<ApiResponse<FileDeliveryDtos.UnifiedDownloadDecision>> decideDownload(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
            ApiResponse.success(service.decideDownload(
                projectId, fileId, workspaceToken, idempotencyKey
            ))
        );
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}"
            + "/revisions/{revisionId}/download-decisions"
    )
    public ResponseEntity<ApiResponse<FileDeliveryDtos.UnifiedDownloadDecision>>
        decideRevisionDownload(
            @PathVariable Long projectId,
            @PathVariable String fileId,
            @PathVariable String revisionId,
            @RequestHeader(
                name = CollaborationController.SESSION_HEADER,
                required = false
            ) String workspaceToken,
            @RequestHeader("Idempotency-Key") String idempotencyKey
        ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
            ApiResponse.success(service.decideRevisionDownload(
                projectId, fileId, revisionId, workspaceToken, idempotencyKey
            ))
        );
    }
}
