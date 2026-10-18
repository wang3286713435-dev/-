package com.zhuoyu.delivery.integration.bimlw;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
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
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "delivery.bim-lw.viewer.enabled", havingValue = "true")
public class DataHubBimLwPreviewShareController {

    private static final String ROOT = "/api/data-steward/projects/{projectId}/bim-lw";

    private final SecurityPrincipalAccessor principals;
    private final BimLwPreviewShareService service;

    public DataHubBimLwPreviewShareController(
        SecurityPrincipalAccessor principals,
        BimLwPreviewShareService service
    ) {
        this.principals = principals;
        this.service = service;
    }

    @GetMapping(ROOT + "/models/{modelId}/versions")
    @Operation(operationId = "readDataHubBimLwModelTimeline")
    public ResponseEntity<ApiResponse<ModelTimeline>> timeline(
        @PathVariable long projectId,
        @PathVariable String modelId
    ) {
        return noStore(service.timeline(userId(), projectId, modelId));
    }

    @PostMapping(ROOT + "/models/{modelId}/revisions/{revisionId}/preview-shares")
    @Operation(operationId = "createDataHubBimLwPreviewShare")
    public ResponseEntity<ApiResponse<PreviewShare>> create(
        @PathVariable long projectId,
        @PathVariable String modelId,
        @PathVariable String revisionId,
        @Valid @RequestBody CreatePreviewShareRequest request
    ) {
        return noStore(service.createOrReuse(
            userId(), projectId, modelId, revisionId, request.expiresAt()
        ));
    }

    @PatchMapping(ROOT + "/preview-shares/{shareId}/expiry")
    @Operation(operationId = "extendDataHubBimLwPreviewShare")
    public ResponseEntity<ApiResponse<PreviewShare>> extend(
        @PathVariable long projectId,
        @PathVariable String shareId,
        @Valid @RequestBody ExtendPreviewShareRequest request
    ) {
        return noStore(service.extend(userId(), projectId, shareId, request.expiresAt()));
    }

    @DeleteMapping(ROOT + "/preview-shares/{shareId}")
    @Operation(operationId = "revokeDataHubBimLwPreviewShare")
    public ResponseEntity<ApiResponse<Void>> revoke(
        @PathVariable long projectId,
        @PathVariable String shareId
    ) {
        service.revoke(userId(), projectId, shareId);
        return noStore(null);
    }

    private long userId() {
        return principals.requireCurrentCompanyPrincipal().userId();
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
