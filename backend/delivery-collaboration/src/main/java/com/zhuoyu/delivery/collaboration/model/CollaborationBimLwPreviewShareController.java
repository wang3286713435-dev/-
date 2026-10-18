package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.CreatePreviewShareRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ExtendPreviewShareRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ModelTimeline;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewShare;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "delivery.bim-lw.viewer.enabled", havingValue = "true")
public class CollaborationBimLwPreviewShareController {

    private static final String ROOT = "/api/collaboration/projects/{projectId}/bim-lw";
    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    private final WorkspaceAccessService workspaces;
    private final BimLwPreviewShareService service;

    public CollaborationBimLwPreviewShareController(
        WorkspaceAccessService workspaces,
        BimLwPreviewShareService service
    ) {
        this.workspaces = workspaces;
        this.service = service;
    }

    @GetMapping(ROOT + "/models/{modelId}/versions")
    @Operation(operationId = "readCollaborationBimLwModelTimeline")
    public ResponseEntity<ApiResponse<ModelTimeline>> timeline(
        @PathVariable long projectId,
        @PathVariable String modelId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        return noStore(service.timeline(userId(projectId, workspaceToken), projectId, modelId));
    }

    @PostMapping(ROOT + "/models/{modelId}/revisions/{revisionId}/preview-shares")
    @Operation(operationId = "createCollaborationBimLwPreviewShare")
    public ResponseEntity<ApiResponse<PreviewShare>> create(
        @PathVariable long projectId,
        @PathVariable String modelId,
        @PathVariable String revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @Valid @RequestBody CreatePreviewShareRequest request
    ) {
        return noStore(service.createOrReuse(
            userId(projectId, workspaceToken), projectId, modelId, revisionId,
            request.expiresAt()
        ));
    }

    @PatchMapping(ROOT + "/preview-shares/{shareId}/expiry")
    @Operation(operationId = "extendCollaborationBimLwPreviewShare")
    public ResponseEntity<ApiResponse<PreviewShare>> extend(
        @PathVariable long projectId,
        @PathVariable String shareId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @Valid @RequestBody ExtendPreviewShareRequest request
    ) {
        return noStore(service.extend(
            userId(projectId, workspaceToken), projectId, shareId, request.expiresAt()
        ));
    }

    @DeleteMapping(ROOT + "/preview-shares/{shareId}")
    @Operation(operationId = "revokeCollaborationBimLwPreviewShare")
    public ResponseEntity<ApiResponse<Void>> revoke(
        @PathVariable long projectId,
        @PathVariable String shareId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        service.revoke(userId(projectId, workspaceToken), projectId, shareId);
        return noStore(null);
    }

    private long userId(long projectId, String workspaceToken) {
        return workspaces.requireAccess(projectId, workspaceToken, BIM_VIEW).userId();
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
