package com.zhuoyu.delivery.integration.filedelivery;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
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
public class DataHubFileDeliveryController {

    private static final String ROOT = "/api/data-steward/file-delivery";
    private static final String PROJECT = ROOT + "/projects/{projectId}";

    private final SecurityPrincipalAccessor principals;
    private final DataHubFileDeliveryFacade facade;

    public DataHubFileDeliveryController(
        SecurityPrincipalAccessor principals,
        DataHubFileDeliveryFacade facade
    ) {
        this.principals = principals;
        this.facade = facade;
    }

    @PostMapping(PROJECT + "/files/{fileId}/preparations")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.DeliveryPreparation>> prepare(
        @PathVariable long projectId,
        @PathVariable String fileId
    ) {
        return noStore(facade.prepare(userId(), projectId, fileId));
    }

    @GetMapping(ROOT + "/cache-usage")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.CacheUsageSummary>> cacheUsage() {
        return noStore(facade.cacheUsage(userId()));
    }

    @GetMapping(PROJECT + "/preparations/{preparationId}")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.DeliveryPreparation>> readPreparation(
        @PathVariable long projectId,
        @PathVariable String preparationId
    ) {
        return noStore(facade.readPreparation(userId(), projectId, preparationId));
    }

    @PostMapping(PROJECT + "/files/{fileId}/shares")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareCreateResult>> createShare(
        @PathVariable long projectId,
        @PathVariable String fileId,
        @RequestBody FileDeliveryDtos.ShareCreateRequest request
    ) {
        return noStore(facade.createShare(userId(), projectId, fileId, request));
    }

    @PostMapping(PROJECT + "/files/{fileId}/download-sessions")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.AuthenticatedDownloadSession>> download(
        @PathVariable long projectId,
        @PathVariable String fileId,
        @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        return noStore(facade.createDownloadSession(
            userId(), projectId, fileId, idempotencyKey
        ));
    }

    @PostMapping(PROJECT + "/files/{fileId}/download-decisions")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.UnifiedDownloadDecision>> decideDownload(
        @PathVariable long projectId,
        @PathVariable String fileId,
        @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        return noStore(facade.decideDownload(
            userId(), projectId, fileId, idempotencyKey
        ));
    }

    @PostMapping(
        PROJECT + "/files/{fileId}/revisions/{revisionId}/download-decisions"
    )
    public ResponseEntity<ApiResponse<FileDeliveryDtos.UnifiedDownloadDecision>>
        decideRevisionDownload(
            @PathVariable long projectId,
            @PathVariable String fileId,
            @PathVariable String revisionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey
        ) {
        return noStore(facade.decideRevisionDownload(
            userId(), projectId, fileId, revisionId, idempotencyKey
        ));
    }

    @GetMapping(PROJECT + "/files/{fileId}/shares")
    public ResponseEntity<ApiResponse<List<FileDeliveryDtos.ShareGrant>>> listShares(
        @PathVariable long projectId,
        @PathVariable String fileId
    ) {
        return noStore(facade.listShares(userId(), projectId, fileId));
    }

    @GetMapping(PROJECT + "/shares/{shareId}")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareGrant>> readShare(
        @PathVariable long projectId,
        @PathVariable String shareId
    ) {
        return noStore(facade.readShare(userId(), projectId, shareId));
    }

    @PostMapping(PROJECT + "/shares/{shareId}:renew")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareGrant>> renewShare(
        @PathVariable long projectId,
        @PathVariable String shareId,
        @RequestBody FileDeliveryDtos.ShareRenewRequest request
    ) {
        return noStore(facade.renewShare(userId(), projectId, shareId, request));
    }

    @PostMapping(PROJECT + "/shares/{shareId}:revoke")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareGrant>> revokeShare(
        @PathVariable long projectId,
        @PathVariable String shareId
    ) {
        return noStore(facade.revokeShare(userId(), projectId, shareId));
    }

    private long userId() {
        return principals.requireCurrentCompanyPrincipal().userId();
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
