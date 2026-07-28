package com.zhuoyu.delivery.mobile.change;

import com.zhuoyu.delivery.datasteward.change.ProjectChangeApplicationService;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeDtos.ProjectChangesDto;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mobile/v1/projects/{projectId}/changes")
public class MobileProjectChangeController {

    private final MobileFeatureGate features;
    private final MobilePrincipalAccessor principals;
    private final ProjectChangeApplicationService changes;

    public MobileProjectChangeController(
        MobileFeatureGate features,
        MobilePrincipalAccessor principals,
        ProjectChangeApplicationService changes
    ) {
        this.features = features;
        this.principals = principals;
        this.changes = changes;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<ProjectChangesDto>> poll(
        @PathVariable Long projectId,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "50") int limit
    ) {
        features.requireMobile();
        Long userId = principals.requireCurrent().principal().userId();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(
                changes.poll(userId, projectId, afterCursor, limit)
            ));
    }
}
