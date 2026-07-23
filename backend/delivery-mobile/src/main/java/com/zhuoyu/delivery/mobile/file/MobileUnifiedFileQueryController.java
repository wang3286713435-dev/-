package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MobileUnifiedFileQueryController {

    private final MobileFeatureGate features;
    private final MobilePrincipalAccessor principals;
    private final MobileUnifiedFileQueryService service;

    public MobileUnifiedFileQueryController(
        MobileFeatureGate features,
        MobilePrincipalAccessor principals,
        MobileUnifiedFileQueryService service
    ) {
        this.features = features;
        this.principals = principals;
        this.service = service;
    }

    @GetMapping(MobileUnifiedFileRoutes.ROOT)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.BrowserPage>> root(
        @PathVariable Long projectId,
        @RequestParam(defaultValue = "50") int limit,
        @RequestParam(required = false) String cursor
    ) {
        features.requireMobile();
        return noStore(service.root(
            principals.requireCurrent(),
            projectId,
            limit,
            cursor
        ));
    }

    @GetMapping(MobileUnifiedFileRoutes.DIRECTORY_ENTRIES)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.BrowserPage>> entries(
        @PathVariable Long projectId,
        @PathVariable String directoryId,
        @RequestParam(defaultValue = "50") int limit,
        @RequestParam(required = false) String cursor
    ) {
        features.requireMobile();
        return noStore(service.entries(
            principals.requireCurrent(),
            projectId,
            directoryId,
            limit,
            cursor
        ));
    }

    @GetMapping(MobileUnifiedFileRoutes.SEARCH)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.BrowserPage>> search(
        @PathVariable Long projectId,
        @RequestParam("q") String query,
        @RequestParam(defaultValue = "PROJECT") FileSearchScope scope,
        @RequestParam(required = false) String directoryId,
        @RequestParam(defaultValue = "50") int limit,
        @RequestParam(required = false) String cursor
    ) {
        features.requireMobile();
        return noStore(service.search(
            principals.requireCurrent(),
            projectId,
            query,
            scope,
            directoryId,
            limit,
            cursor
        ));
    }

    @GetMapping(MobileUnifiedFileRoutes.FILE_DETAIL)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileDetail>> detail(
        @PathVariable Long projectId,
        @PathVariable String fileId
    ) {
        features.requireMobile();
        return noStore(service.detail(
            principals.requireCurrent(),
            projectId,
            fileId
        ));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
