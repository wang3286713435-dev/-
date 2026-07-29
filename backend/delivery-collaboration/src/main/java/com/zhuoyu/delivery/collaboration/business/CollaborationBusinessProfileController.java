package com.zhuoyu.delivery.collaboration.business;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationBusinessWritesFeatureGate;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.ProjectBusinessProfile;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.UpdateProjectBusinessProfileRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationBusinessProfileController {

    private final CollaborationBusinessProfileService service;
    private final CollaborationBusinessWritesFeatureGate featureGate;

    public CollaborationBusinessProfileController(
        CollaborationBusinessProfileService service,
        CollaborationProperties properties
    ) {
        this.service = service;
        this.featureGate = new CollaborationBusinessWritesFeatureGate(
            properties.isBusinessWritesEnabled()
        );
    }

    @GetMapping("/api/collaboration/projects/{projectId}/business-profile")
    public ResponseEntity<ApiResponse<ProjectBusinessProfile>> getProfile(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return noStore(ApiResponse.success(service.getProfile(projectId, workspaceToken)));
    }

    @PutMapping("/api/collaboration/projects/{projectId}/business-profile")
    public ResponseEntity<ApiResponse<ProjectBusinessProfile>> updateProfile(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @RequestBody UpdateProjectBusinessProfileRequest request
    ) {
        featureGate.requireEnabled();
        return noStore(ApiResponse.success(service.updateProfile(projectId, workspaceToken, request)));
    }

    @ExceptionHandler(CollaborationBusinessVersionConflictException.class)
    public ResponseEntity<ApiResponse<ProjectBusinessProfile>> handleVersionConflict(
        CollaborationBusinessVersionConflictException conflict
    ) {
        return ResponseEntity.status(conflict.getStatus())
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.error(
                conflict.getCode(),
                conflict.getMessage(),
                conflict.latestProfile()
            ));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(body);
    }
}
