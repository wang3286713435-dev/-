package com.zhuoyu.delivery.collaboration.portal;

import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestHeader;

@RestController
public class CollaborationPortalController {

    private final CollaborationPortalService service;

    public CollaborationPortalController(CollaborationPortalService service) {
        this.service = service;
    }

    @GetMapping("/api/collaboration/me/projects")
    public ResponseEntity<ApiResponse<List<PortalDtos.ProjectSummary>>> projects(
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String lobbyCookie
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.listProjects(lobbyCookie)));
    }

    @PostMapping("/api/collaboration/projects/{projectId}:enter")
    public ResponseEntity<ApiResponse<CollaborationDtos.WorkspaceSessionResponse>> enterProject(
        @PathVariable Long projectId,
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String lobbyCookie
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.enterProject(lobbyCookie, projectId)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/members")
    public ResponseEntity<ApiResponse<List<PortalDtos.ProjectMember>>> members(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.listMembers(projectId, workspaceToken)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/roles")
    public ResponseEntity<ApiResponse<List<PortalDtos.ProjectRole>>> roles(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.listRoles(projectId, workspaceToken)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/units")
    public ResponseEntity<ApiResponse<List<PortalDtos.ProjectUnit>>> units(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.listUnits(projectId, workspaceToken)));
    }
}
