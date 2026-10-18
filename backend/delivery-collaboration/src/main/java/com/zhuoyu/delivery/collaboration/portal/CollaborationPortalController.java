package com.zhuoyu.delivery.collaboration.portal;

import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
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
    private final CollaborationOriginGuard originGuard;

    public CollaborationPortalController(
        CollaborationPortalService service,
        CollaborationOriginGuard originGuard
    ) {
        this.service = service;
        this.originGuard = originGuard;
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
    public ResponseEntity<ApiResponse<CollaborationDtos.BoundWorkspaceResponse>> enterProject(
        @PathVariable Long projectId,
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String lobbyCookie,
        @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin,
        @RequestHeader(
            name = CollaborationWebAuthController.CSRF_HEADER,
            required = false
        ) String rawCsrfToken
    ) {
        originGuard.requireExact(origin);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.enterProject(
                lobbyCookie,
                rawCsrfToken,
                projectId
            )));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/members")
    public ResponseEntity<ApiResponse<List<PortalDtos.CollaborationProjectMemberDirectoryEntry>>> members(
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
