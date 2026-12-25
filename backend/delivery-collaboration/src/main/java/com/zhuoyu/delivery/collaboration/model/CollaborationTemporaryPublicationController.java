package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.DeleteTemporaryPublicationResult;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.ReviewHandoffResponse;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(
    name = "delivery.bim-lw.temp-publish.enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class CollaborationTemporaryPublicationController {

    private static final String BASE =
        "/api/collaboration/projects/{projectId}/temporary-publications";

    private final CollaborationTemporaryPublicationService service;

    public CollaborationTemporaryPublicationController(CollaborationTemporaryPublicationService service) {
        this.service = service;
    }

    @GetMapping(BASE)
    @Operation(operationId = "listCollaborationTemporaryModelPublications")
    public ResponseEntity<ApiResponse<TemporaryPublicationListResponse>> list(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        return noStore(service.list(projectId, workspaceToken));
    }

    @PostMapping(BASE)
    @Operation(operationId = "createCollaborationTemporaryModelPublication")
    public ResponseEntity<ApiResponse<TemporaryPublicationItem>> create(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @Valid @RequestBody CreateTemporaryPublicationRequest request
    ) {
        return noStore(service.create(projectId, workspaceToken, request));
    }

    @PostMapping(BASE + "/{publicationId}:extend")
    @Operation(operationId = "extendCollaborationTemporaryModelPublication")
    public ResponseEntity<ApiResponse<TemporaryPublicationItem>> extend(
        @PathVariable Long projectId,
        @PathVariable String publicationId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @Valid @RequestBody RenewTemporaryPublicationRequest request
    ) {
        return noStore(service.extend(projectId, publicationId, workspaceToken, request));
    }

    @PostMapping(BASE + "/{publicationId}:republish")
    @Operation(operationId = "republishCollaborationTemporaryModelPublication")
    public ResponseEntity<ApiResponse<TemporaryPublicationItem>> republish(
        @PathVariable Long projectId,
        @PathVariable String publicationId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @Valid @RequestBody RenewTemporaryPublicationRequest request
    ) {
        return noStore(service.republish(projectId, publicationId, workspaceToken, request));
    }

    @PostMapping(BASE + "/review-handoff")
    public ResponseEntity<ApiResponse<ReviewHandoffResponse>> reviewHandoff(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        return noStore(service.issueReviewHandoff(projectId, workspaceToken));
    }

    @DeleteMapping(BASE + "/{publicationId}")
    @Operation(operationId = "deleteCollaborationTemporaryModelPublication")
    public ResponseEntity<ApiResponse<DeleteTemporaryPublicationResult>> delete(
        @PathVariable Long projectId,
        @PathVariable String publicationId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        return noStore(service.delete(projectId, publicationId, workspaceToken));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
