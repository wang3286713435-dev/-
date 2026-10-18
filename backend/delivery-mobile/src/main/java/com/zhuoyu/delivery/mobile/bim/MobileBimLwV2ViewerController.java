package com.zhuoyu.delivery.mobile.bim;

import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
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
public class MobileBimLwV2ViewerController {

    private static final String ROOT = "/api/mobile/v1/projects/{projectId}/bim-lw";

    private final MobilePrincipalAccessor principals;
    private final BimLwV2ViewerAccessService viewer;

    public MobileBimLwV2ViewerController(
        MobilePrincipalAccessor principals,
        BimLwV2ViewerAccessService viewer
    ) {
        this.principals = principals;
        this.viewer = viewer;
    }

    @GetMapping(ROOT + "/ready-models")
    @Operation(operationId = "listMobileBimLwReadyModels")
    public ResponseEntity<ApiResponse<ReadyModelPage>> readyModels(
        @PathVariable long projectId,
        @RequestParam(defaultValue = "50") int pageSize,
        @RequestParam(required = false) String cursor
    ) {
        return noStore(viewer.readyModels(userId(), projectId, pageSize, cursor));
    }

    @PostMapping(ROOT + "/models/{modelId}/revisions/{revisionId}/viewer-launches")
    @Operation(operationId = "createMobileBimLwViewerLaunch")
    public ResponseEntity<ApiResponse<ViewerLaunch>> launch(
        @PathVariable long projectId,
        @PathVariable String modelId,
        @PathVariable String revisionId
    ) {
        return noStore(viewer.issueGeometryLaunch(
            userId(), projectId, modelId, revisionId, BimLwV2ViewerSurface.MOBILE
        ));
    }

    @PostMapping(ROOT + "/viewer-launches:exchange")
    @Operation(operationId = "exchangeMobileBimLwViewerLaunch")
    public ResponseEntity<ApiResponse<ViewerSession>> exchange(
        @PathVariable long projectId,
        @RequestBody ViewerLaunchExchangeRequest request
    ) {
        return noStore(viewer.exchangeLaunch(
            userId(), projectId, request.launchCode(), BimLwV2ViewerSurface.MOBILE
        ));
    }

    @GetMapping(ROOT + "/viewer-session/artifacts")
    @Operation(operationId = "listMobileBimLwViewerArtifacts")
    public ResponseEntity<ApiResponse<ViewerArtifactCatalog>> catalog(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle
    ) {
        return noStore(viewer.catalogWithViewerSession(
            projectId, sessionHandle, BimLwV2ViewerSurface.MOBILE
        ));
    }

    @GetMapping(ROOT + "/viewer-session/components")
    @Operation(operationId = "listMobileBimLwViewerComponents")
    public ResponseEntity<ApiResponse<ComponentPage>> components(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @RequestParam(required = false) String search,
        @RequestParam(defaultValue = "100") int pageSize,
        @RequestParam(required = false) String cursor
    ) {
        return noStore(viewer.componentsWithViewerSession(
            projectId, sessionHandle, BimLwV2ViewerSurface.MOBILE,
            search, pageSize, cursor
        ));
    }

    @GetMapping(ROOT + "/viewer-session/artifacts/{artifactHandle}/content")
    @Operation(operationId = "readMobileBimLwViewerArtifactContent")
    public ResponseEntity<Resource> content(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @PathVariable String artifactHandle,
        @RequestHeader(name = HttpHeaders.RANGE, required = false) String range
    ) {
        return BimLwV2ViewerHttpResponse.content(viewer.openArtifactWithViewerSession(
            projectId, sessionHandle, artifactHandle,
            BimLwV2ViewerSurface.MOBILE, range
        ));
    }

    @RequestMapping(
        path = ROOT + "/viewer-session/artifacts/{artifactHandle}/content",
        method = RequestMethod.HEAD
    )
    @Operation(operationId = "headMobileBimLwViewerArtifactContent")
    public ResponseEntity<Void> head(
        @PathVariable long projectId,
        @RequestHeader(BimLwV2ViewerHeaders.SESSION) String sessionHandle,
        @PathVariable String artifactHandle
    ) {
        return BimLwV2ViewerHttpResponse.head(viewer.probeArtifactWithViewerSession(
            projectId, sessionHandle, artifactHandle,
            BimLwV2ViewerSurface.MOBILE
        ));
    }

    private long userId() {
        return principals.requireCurrent().principal().userId();
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
