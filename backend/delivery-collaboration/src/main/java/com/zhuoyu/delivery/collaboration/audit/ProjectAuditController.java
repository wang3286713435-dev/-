package com.zhuoyu.delivery.collaboration.audit;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditDtos.AuditEventPage;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProjectAuditController {

    private final ProjectAuditQueryService service;

    public ProjectAuditController(ProjectAuditQueryService service) {
        this.service = service;
    }

    @GetMapping("/api/collaboration/projects/{projectId}/audit-events")
    public ResponseEntity<ApiResponse<AuditEventPage>> listCollaborationAuditEvents(
        @PathVariable Long projectId,
        @RequestHeader(
            name = CollaborationController.SESSION_HEADER,
            required = false
        ) String workspaceToken,
        @RequestParam(required = false) String cursor,
        @RequestParam(defaultValue = "50") int limit
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.list(
                projectId,
                workspaceToken,
                cursor,
                limit
            )));
    }
}
