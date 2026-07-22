package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationModelController {

    private final CollaborationModelService service;
    private final CollaborationProperties properties;

    public CollaborationModelController(
        CollaborationModelService service,
        CollaborationProperties properties
    ) {
        this.service = service;
        this.properties = properties;
    }

    @GetMapping("/api/collaboration/projects/{projectId}/models")
    public ResponseEntity<ApiResponse<List<CollaborationBimDtos.ModelSummary>>> listModels(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return noStore(ApiResponse.success(service.listModels(projectId, workspaceToken)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/models/{modelId}")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.ModelSummary>> getModel(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return noStore(ApiResponse.success(service.getModel(projectId, modelId, workspaceToken)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/models/{modelId}/versions")
    public ResponseEntity<ApiResponse<List<CollaborationBimDtos.ModelRevision>>> listVersions(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return noStore(ApiResponse.success(service.listVersions(projectId, modelId, workspaceToken)));
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}/notes"
    )
    public ResponseEntity<ApiResponse<Void>> addRevisionNote(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @PathVariable Long revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestBody CollaborationBimDtos.AddModelRevisionNoteRequest request
    ) {
        service.addRevisionNote(projectId, modelId, revisionId, workspaceToken, request);
        return noStore(ApiResponse.success());
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}:retry-processing"
    )
    public ResponseEntity<ApiResponse<CollaborationBimDtos.ModelRevision>> retryProcessing(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @PathVariable Long revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return noStore(ApiResponse.success(
            service.retryProcessing(projectId, modelId, revisionId, workspaceToken)
        ));
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}/viewer-tickets"
    )
    public ResponseEntity<ApiResponse<CollaborationBimDtos.ViewerAccessTicket>> createViewerTicket(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @PathVariable Long revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        CollaborationModelService.IssuedViewerTicket issued = service.createViewerTicket(
            projectId,
            modelId,
            revisionId,
            workspaceToken
        );
        ResponseCookie cookie = ResponseCookie
            .from(CollaborationController.VIEWER_COOKIE, issued.cookieValue())
            .httpOnly(true)
            .secure(properties.isViewerCookieSecure())
            .sameSite("Lax")
            .path(issued.cookiePath())
            .maxAge(issued.maxAge())
            .build();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, cookie.toString())
            .body(ApiResponse.success(issued.ticket()));
    }

    @PostMapping(
        "/api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}/download-tickets"
    )
    public ResponseEntity<ApiResponse<CollaborationBimDtos.AssetAccessTicket>> createDownloadTicket(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @PathVariable Long revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return noStore(ApiResponse.success(
            service.createDownloadTicket(projectId, modelId, revisionId, workspaceToken)
        ));
    }

    @PatchMapping("/api/collaboration/projects/{projectId}/models/{modelId}/engineering-node")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.ModelSummary>> moveEngineeringNode(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestBody CollaborationBimDtos.UpdateModelEngineeringNodeRequest request
    ) {
        return noStore(ApiResponse.success(
            service.moveEngineeringNode(projectId, modelId, workspaceToken, request)
        ));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/models/{modelId}:archive")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.ModelSummary>> archive(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return noStore(ApiResponse.success(service.archive(projectId, modelId, workspaceToken)));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/models/{modelId}:restore")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.ModelSummary>> restore(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return noStore(ApiResponse.success(service.restore(projectId, modelId, workspaceToken)));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(ApiResponse<T> body) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(body);
    }
}
