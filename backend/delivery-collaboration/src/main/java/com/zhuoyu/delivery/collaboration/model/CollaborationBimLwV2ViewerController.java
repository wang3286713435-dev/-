package com.zhuoyu.delivery.collaboration.model;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCatalog;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ComponentPage;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerLaunch;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerLaunchExchangeRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerSession;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ReadyModelPage;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerHttpResponse;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerHeaders;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerSurface;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(
    name = "delivery.bim-lw.viewer.enabled",
    havingValue = "true"
)
public class CollaborationBimLwV2ViewerController {

    private static final String ROOT = "/api/collaboration/projects/{projectId}/bim-lw";
    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    private final WorkspaceAccessService workspaces;
    private final BimLwV2ViewerAccessService viewer;

    public CollaborationBimLwV2ViewerController(
        WorkspaceAccessService workspaces,
        BimLwV2ViewerAccessService viewer
    ) {
        this.workspaces = workspaces;
        this.viewer = viewer;
    }

    @GetMapping(ROOT + "/ready-models")
    @Operation(operationId = "listCollaborationBimLwReadyModels")
    public ResponseEntity<ApiResponse<ReadyModelPage>> readyModels(
        @PathVariable long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @RequestParam(defaultValue = "50") int pageSize,
        @RequestParam(required = false) String cursor
    ) {
        return noStore(viewer.readyModels(
            userId(projectId, workspaceToken), projectId, pageSize, cursor
        ));
    }

    @PostMapping(ROOT + "/models/{modelId}/revisions/{revisionId}/viewer-launches")
    @Operation(operationId = "createCollaborationBimLwViewerLaunch")
    public ResponseEntity<ApiResponse<ViewerLaunch>> launch(
        @PathVariable long projectId,
        @PathVariable String modelId,
        @PathVariable String revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        long userId = userId(projectId, workspaceToken);
        return noStore(viewer.issueGeometryLaunch(
            userId, projectId, modelId, revisionId, BimLwV2ViewerSurface.COLLAB
        ));
    }

    @PostMapping(ROOT + "/viewer-launches:exchange")
    @Operation(operationId = "exchangeCollaborationBimLwViewerLaunch")
    public ResponseEntity<ApiResponse<ViewerSession>> exchange(
        @PathVariable long projectId,
        @RequestBody ViewerLaunchExchangeRequest request,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        return noStore(viewer.exchangeLaunch(
            userId(projectId, workspaceToken), projectId, request.launchCode(),
            BimLwV2ViewerSurface.COLLAB
        ));
    }

    @GetMapping(ROOT + "/viewer-session/artifacts")
    @Operation(operationId = "listCollaborationBimLwViewerArtifacts")
    public ResponseEntity<ApiResponse<ViewerArtifactCatalog>> catalog(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle
    ) {
        return noStore(viewer.catalogWithViewerSession(
            projectId, sessionHandle,
            BimLwV2ViewerSurface.COLLAB
        ));
    }

    @GetMapping(ROOT + "/viewer-session/components")
    @Operation(operationId = "listCollaborationBimLwViewerComponents")
    public ResponseEntity<ApiResponse<ComponentPage>> components(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @RequestParam(required = false) String search,
        @RequestParam(defaultValue = "100") int pageSize,
        @RequestParam(required = false) String cursor
    ) {
        return noStore(viewer.componentsWithViewerSession(
            projectId, sessionHandle,
            BimLwV2ViewerSurface.COLLAB, search, pageSize, cursor
        ));
    }

    @GetMapping(ROOT + "/viewer-session/artifacts/{artifactHandle}/content")
    @Operation(operationId = "readCollaborationBimLwViewerArtifactContent")
    public ResponseEntity<Resource> content(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @PathVariable String artifactHandle,
        @RequestHeader(name = HttpHeaders.RANGE, required = false) String range
    ) {
        return BimLwV2ViewerHttpResponse.content(viewer.openArtifactWithViewerSession(
            projectId, sessionHandle, artifactHandle,
            BimLwV2ViewerSurface.COLLAB, range
        ));
    }

    @RequestMapping(
        path = ROOT + "/viewer-session/artifacts/{artifactHandle}/content",
        method = RequestMethod.HEAD
    )
    @Operation(operationId = "headCollaborationBimLwViewerArtifactContent")
    public ResponseEntity<Void> head(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @PathVariable String artifactHandle
    ) {
        return BimLwV2ViewerHttpResponse.head(viewer.probeArtifactWithViewerSession(
            projectId, sessionHandle, artifactHandle,
            BimLwV2ViewerSurface.COLLAB
        ));
    }

    private long userId(long projectId, String workspaceToken) {
        return workspaces.requireAccess(projectId, workspaceToken, BIM_VIEW).userId();
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
