package com.zhuoyu.delivery.collaboration.controller;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchResponse;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.ProjectContextResponse;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationController {

    public static final String SESSION_HEADER = "X-Collaboration-Session";

    private final CollaborationApplicationService service;

    @Autowired
    public CollaborationController(CollaborationApplicationService service) {
        this.service = service;
    }

    public CollaborationController(
        CollaborationApplicationService service,
        CollaborationProperties properties
    ) {
        this(service);
    }

    @PostMapping("/api/core/projects/{projectId}/collaboration-launch-tickets")
    public ResponseEntity<ApiResponse<LaunchResponse>> createLaunchTicket(
        @PathVariable Long projectId,
        @Valid @RequestBody LaunchRequest request
    ) {
        return noStore(ApiResponse.success(service.createLaunchTicket(projectId, request)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/context")
    public ResponseEntity<ApiResponse<ProjectContextResponse>> context(
        @PathVariable Long projectId,
        @RequestHeader(name = SESSION_HEADER, required = false) String sessionToken
    ) {
        return noStore(ApiResponse.success(service.requireContext(projectId, sessionToken)));
    }

    private <T> ResponseEntity<ApiResponse<T>> noStore(ApiResponse<T> body) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(body);
    }
}
