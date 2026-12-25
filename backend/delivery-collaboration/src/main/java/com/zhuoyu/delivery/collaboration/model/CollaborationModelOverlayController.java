package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.CreateOverlayInput;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.ExtendOverlayInput;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.OverlayCandidateDto;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.OverlayDetailDto;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.OverlayJobDto;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.OverlayJobSubmissionDto;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.OverlayMemberDto;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.OverlaySummaryDto;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.ReviewHandoffDto;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway.UpdateMemberAlignmentInput;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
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
@ConditionalOnProperty(
    name = "delivery.collaboration.model-overlay.enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class CollaborationModelOverlayController {

    private static final String BASE = "/api/collaboration/projects/{projectId}/overlays";
    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final CollaborationModelOverlayGateway gateway;

    public CollaborationModelOverlayController(
        WorkspaceAccessService workspaceAccess,
        CollaborationModelOverlayGateway gateway
    ) {
        this.workspaceAccess = workspaceAccess;
        this.gateway = gateway;
    }

    @GetMapping(BASE)
    public ResponseEntity<ApiResponse<List<OverlaySummaryDto>>> list(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.listOverlays(projectId));
    }

    @GetMapping(BASE + "/candidates")
    public ResponseEntity<ApiResponse<List<OverlayCandidateDto>>> listCandidates(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.listCandidates(projectId));
    }

    @GetMapping(BASE + "/jobs")
    public ResponseEntity<ApiResponse<List<OverlayJobDto>>> listJobs(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.listOverlayJobs(projectId));
    }

    @PostMapping(BASE + "/jobs")
    public ResponseEntity<ApiResponse<OverlayJobSubmissionDto>> submitJob(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody CreateOverlayInput request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.submitOverlayJob(context.userId(), projectId, request));
    }

    @PostMapping(BASE + "/jobs/{jobHandle}:retry")
    public ResponseEntity<ApiResponse<OverlayJobDto>> retryJob(
        @PathVariable Long projectId,
        @PathVariable String jobHandle,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.retryOverlayJob(context.userId(), projectId, jobHandle));
    }

    @DeleteMapping(BASE + "/jobs/{jobHandle}")
    public ResponseEntity<ApiResponse<Void>> cancelJob(
        @PathVariable Long projectId,
        @PathVariable String jobHandle,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        gateway.cancelOverlayJob(context.userId(), projectId, jobHandle);
        return noStore(null);
    }

    @GetMapping(BASE + "/{overlayHandle}")
    public ResponseEntity<ApiResponse<OverlayDetailDto>> detail(
        @PathVariable Long projectId,
        @PathVariable String overlayHandle,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.getOverlay(projectId, overlayHandle));
    }

    @PostMapping(BASE)
    public ResponseEntity<ApiResponse<OverlayDetailDto>> create(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody CreateOverlayInput request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.createOverlay(context.userId(), projectId, request));
    }

    @PostMapping(BASE + "/{overlayHandle}:extend")
    public ResponseEntity<ApiResponse<OverlayDetailDto>> extend(
        @PathVariable Long projectId,
        @PathVariable String overlayHandle,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody ExtendOverlayInput request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.extendOverlay(context.userId(), projectId, overlayHandle, request));
    }

    @DeleteMapping(BASE + "/{overlayHandle}")
    public ResponseEntity<ApiResponse<Void>> archive(
        @PathVariable Long projectId,
        @PathVariable String overlayHandle,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        gateway.archiveOverlay(context.userId(), projectId, overlayHandle);
        return noStore(null);
    }

    @PatchMapping(BASE + "/{overlayHandle}/members/{memberKey}/alignment")
    public ResponseEntity<ApiResponse<OverlayMemberDto>> saveAlignment(
        @PathVariable Long projectId,
        @PathVariable String overlayHandle,
        @PathVariable String memberKey,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UpdateMemberAlignmentInput request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.saveMemberAlignment(
            context.userId(), projectId, overlayHandle, memberKey, request
        ));
    }

    @PostMapping(BASE + "/review-handoff")
    public ResponseEntity<ApiResponse<ReviewHandoffDto>> reviewHandoff(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, BIM_VIEW);
        return noStore(gateway.issueReviewHandoff(context.userId(), projectId));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
