package com.zhuoyu.delivery.integration.bimlw;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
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
public class DataHubBimLwV2ViewerController {

    private static final String ROOT = "/api/data-steward/projects/{projectId}/bim-lw";

    private final SecurityPrincipalAccessor principals;
    private final BimLwV2ViewerAccessService viewer;

    public DataHubBimLwV2ViewerController(
        SecurityPrincipalAccessor principals,
        BimLwV2ViewerAccessService viewer
    ) {
        this.principals = principals;
        this.viewer = viewer;
    }

    @GetMapping(ROOT + "/ready-models")
    @Operation(operationId = "listDataHubBimLwReadyModels")
    public ResponseEntity<ApiResponse<ReadyModelPage>> readyModels(
        @PathVariable long projectId,
        @RequestParam(defaultValue = "50") int pageSize,
        @RequestParam(required = false) String cursor
    ) {
        return noStore(viewer.readyModels(userId(), projectId, pageSize, cursor));
    }

    @PostMapping(ROOT + "/models/{modelId}/revisions/{revisionId}/viewer-launches")
    @Operation(operationId = "createDataHubBimLwViewerLaunch")
    public ResponseEntity<ApiResponse<ViewerLaunch>> launch(
        @PathVariable long projectId,
        @PathVariable String modelId,
        @PathVariable String revisionId
    ) {
        return noStore(viewer.issueGeometryLaunch(
            userId(), projectId, modelId, revisionId, BimLwV2ViewerSurface.DATAHUB
        ));
    }

    @PostMapping(ROOT + "/viewer-launches:exchange")
    @Operation(operationId = "exchangeDataHubBimLwViewerLaunch")
    public ResponseEntity<ApiResponse<ViewerSession>> exchange(
        @PathVariable long projectId,
        @RequestBody ViewerLaunchExchangeRequest request
    ) {
        return noStore(viewer.exchangeLaunch(
            userId(), projectId, request.launchCode(), BimLwV2ViewerSurface.DATAHUB
        ));
    }

    @GetMapping(ROOT + "/viewer-session/artifacts")
    @Operation(operationId = "listDataHubBimLwViewerArtifacts")
    public ResponseEntity<ApiResponse<ViewerArtifactCatalog>> catalog(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle
    ) {
        return noStore(viewer.catalogWithViewerSession(
            projectId, sessionHandle, BimLwV2ViewerSurface.DATAHUB
        ));
    }

    @GetMapping(ROOT + "/viewer-session/components")
    @Operation(operationId = "listDataHubBimLwViewerComponents")
    public ResponseEntity<ApiResponse<ComponentPage>> components(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @RequestParam(required = false) String search,
        @RequestParam(defaultValue = "100") int pageSize,
        @RequestParam(required = false) String cursor
    ) {
        return noStore(viewer.componentsWithViewerSession(
            projectId, sessionHandle, BimLwV2ViewerSurface.DATAHUB,
            search, pageSize, cursor
        ));
    }

    @GetMapping(ROOT + "/viewer-session/artifacts/{artifactHandle}/content")
    @Operation(operationId = "readDataHubBimLwViewerArtifactContent")
    public ResponseEntity<Resource> content(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @PathVariable String artifactHandle,
        @RequestHeader(name = HttpHeaders.RANGE, required = false) String range
    ) {
        return BimLwV2ViewerHttpResponse.content(viewer.openArtifactWithViewerSession(
            projectId, sessionHandle, artifactHandle,
            BimLwV2ViewerSurface.DATAHUB, range
        ));
    }

    @RequestMapping(
        path = ROOT + "/viewer-session/artifacts/{artifactHandle}/content",
        method = RequestMethod.HEAD
    )
    @Operation(operationId = "headDataHubBimLwViewerArtifactContent")
    public ResponseEntity<Void> head(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @PathVariable String artifactHandle
    ) {
        return BimLwV2ViewerHttpResponse.head(viewer.probeArtifactWithViewerSession(
            projectId, sessionHandle, artifactHandle,
            BimLwV2ViewerSurface.DATAHUB
        ));
    }

    private long userId() {
        return principals.requireCurrentCompanyPrincipal().userId();
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
