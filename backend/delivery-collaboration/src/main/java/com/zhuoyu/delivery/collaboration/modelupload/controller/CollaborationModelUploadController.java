package com.zhuoyu.delivery.collaboration.modelupload.controller;

import com.zhuoyu.delivery.collaboration.modelupload.application.CollaborationModelUploadService;
import com.zhuoyu.delivery.collaboration.security.CollaborationLegacyModelUploadFeatureGate;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationProtocol;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationModelUploadController {

    private final CollaborationModelUploadService service;
    private final CollaborationLegacyModelUploadFeatureGate featureGate;

    @Autowired
    public CollaborationModelUploadController(
        CollaborationModelUploadService service,
        @Value("${delivery.collaboration.model-upload.enabled:false}") boolean enabled
    ) {
        this.service = service;
        this.featureGate = new CollaborationLegacyModelUploadFeatureGate(enabled);
    }

    public CollaborationModelUploadController(CollaborationModelUploadService service) {
        this(service, false);
    }

    @PostMapping("/api/collaboration/projects/{projectId}/models:prepare-upload")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.PreparedModelUpload>> prepareNewModel(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationProtocol.SESSION_HEADER, required = false) String workspaceToken,
        @RequestBody CollaborationBimDtos.PrepareModelUploadRequest request
    ) {
        featureGate.requireEnabled();
        return noStore(ApiResponse.success(service.prepareNewModel(projectId, workspaceToken, request)));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/models/{modelId}/versions:prepare-upload")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.PreparedModelUpload>> prepareVersion(
        @PathVariable Long projectId,
        @PathVariable Long modelId,
        @RequestHeader(name = CollaborationProtocol.SESSION_HEADER, required = false) String workspaceToken,
        @RequestBody CollaborationBimDtos.PrepareModelUploadRequest request
    ) {
        featureGate.requireEnabled();
        return noStore(ApiResponse.success(
            service.prepareVersion(projectId, modelId, workspaceToken, request)
        ));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.ModelUpload>> getStatus(
        @PathVariable Long projectId,
        @PathVariable String uploadSessionId,
        @RequestHeader(name = CollaborationProtocol.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        return noStore(ApiResponse.success(
            service.getStatus(projectId, uploadSessionId, workspaceToken)
        ));
    }

    @PutMapping("/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}/content")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.ModelUpload>> uploadContent(
        @PathVariable Long projectId,
        @PathVariable String uploadSessionId,
        @RequestHeader(name = CollaborationProtocol.SESSION_HEADER, required = false) String workspaceToken,
        @RequestHeader(name = CollaborationProtocol.UPLOAD_TICKET_HEADER, required = false) String uploadTicket,
        @RequestHeader(name = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
        @RequestHeader(name = HttpHeaders.CONTENT_LENGTH, defaultValue = "-1") long contentLength,
        HttpServletRequest request
    ) throws IOException {
        featureGate.requireEnabled();
        return noStore(ApiResponse.success(service.uploadContent(
            projectId,
            uploadSessionId,
            workspaceToken,
            uploadTicket,
            contentType,
            contentLength,
            request.getInputStream()
        )));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}:finalize")
    public ResponseEntity<ApiResponse<CollaborationBimDtos.FinalizedModelUpload>> finalizeUpload(
        @PathVariable Long projectId,
        @PathVariable String uploadSessionId,
        @RequestHeader(name = CollaborationProtocol.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        return noStore(ApiResponse.success(
            service.finalizeUpload(projectId, uploadSessionId, workspaceToken)
        ));
    }

    @DeleteMapping("/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}")
    public ResponseEntity<ApiResponse<Void>> abort(
        @PathVariable Long projectId,
        @PathVariable String uploadSessionId,
        @RequestHeader(name = CollaborationProtocol.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        service.abort(projectId, uploadSessionId, workspaceToken);
        return noStore(ApiResponse.success(null));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(ApiResponse<T> body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
