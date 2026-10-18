package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MobileFileDeliveryController {

    private final MobileFeatureGate features;
    private final MobilePrincipalAccessor principals;
    private final MobileFileDeliveryService service;

    public MobileFileDeliveryController(
        MobileFeatureGate features,
        MobilePrincipalAccessor principals,
        MobileFileDeliveryService service
    ) {
        this.features = features;
        this.principals = principals;
        this.service = service;
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_DELIVERY_PREPARATIONS)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.DeliveryPreparation>> prepare(
        @PathVariable Long projectId,
        @PathVariable String fileId
    ) {
        features.requireMobile();
        return noStore(service.prepare(principals.requireCurrent(), projectId, fileId));
    }

    @GetMapping(MobileUnifiedFileRoutes.FILE_DELIVERY_PREPARATION)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.DeliveryPreparation>> read(
        @PathVariable Long projectId,
        @PathVariable String preparationId
    ) {
        features.requireMobile();
        return noStore(service.read(principals.requireCurrent(), projectId, preparationId));
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_SHARES)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareCreateResult>> createShare(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestBody FileDeliveryDtos.ShareCreateRequest request
    ) {
        features.requireMobile();
        return noStore(service.createShare(
            principals.requireCurrent(), projectId, fileId, request
        ));
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_SHARE_RESOLVE)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareResolveResult>> resolveShare(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestBody FileDeliveryDtos.ShareCreateRequest request
    ) {
        features.requireMobile();
        return noStore(service.resolveShare(
            principals.requireCurrent(), projectId, fileId, request, idempotencyKey
        ));
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_DELIVERY_DOWNLOAD_SESSION)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.AuthenticatedDownloadSession>> download(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        features.requireMobile();
        return noStore(service.createDownloadSession(
            principals.requireCurrent(), projectId, fileId, idempotencyKey
        ));
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_DOWNLOAD_DECISION)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.UnifiedDownloadDecision>> decideDownload(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        features.requireMobile();
        return noStore(service.decideDownload(
            principals.requireCurrent(), projectId, fileId, idempotencyKey
        ));
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_REVISION_DOWNLOAD_DECISION)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.UnifiedDownloadDecision>>
        decideRevisionDownload(
            @PathVariable Long projectId,
            @PathVariable String fileId,
            @PathVariable String revisionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey
        ) {
        features.requireMobile();
        return noStore(service.decideRevisionDownload(
            principals.requireCurrent(), projectId, fileId, revisionId, idempotencyKey
        ));
    }

    @GetMapping(MobileUnifiedFileRoutes.FILE_SHARES)
    public ResponseEntity<ApiResponse<List<FileDeliveryDtos.ShareGrant>>> listShares(
        @PathVariable Long projectId,
        @PathVariable String fileId
    ) {
        features.requireMobile();
        return noStore(service.listShares(principals.requireCurrent(), projectId, fileId));
    }

    @GetMapping(MobileUnifiedFileRoutes.FILE_SHARE)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareGrant>> readShare(
        @PathVariable Long projectId,
        @PathVariable String shareId
    ) {
        features.requireMobile();
        return noStore(service.readShare(principals.requireCurrent(), projectId, shareId));
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_SHARE_RENEW)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareGrant>> renewShare(
        @PathVariable Long projectId,
        @PathVariable String shareId,
        @RequestBody FileDeliveryDtos.ShareRenewRequest request
    ) {
        features.requireMobile();
        return noStore(service.renewShare(
            principals.requireCurrent(), projectId, shareId, request
        ));
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_SHARE_REVOKE)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareGrant>> revokeShare(
        @PathVariable Long projectId,
        @PathVariable String shareId
    ) {
        features.requireMobile();
        return noStore(service.revokeShare(principals.requireCurrent(), projectId, shareId));
    }

    @PostMapping(MobileUnifiedFileRoutes.FILE_SHARE_RETRY_PREPARATION)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareGrant>> retryPreparation(
        @PathVariable Long projectId,
        @PathVariable String shareId
    ) {
        features.requireMobile();
        return noStore(service.retryPreparation(
            principals.requireCurrent(), projectId, shareId
        ));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
