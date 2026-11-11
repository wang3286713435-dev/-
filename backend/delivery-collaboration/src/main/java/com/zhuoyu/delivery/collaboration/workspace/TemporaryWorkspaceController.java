package com.zhuoyu.delivery.collaboration.workspace;

import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.workspace.TemporaryWorkspaceDtos;
import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class TemporaryWorkspaceController {
    private final TemporaryWorkspaceService service;
    private final CollaborationOriginGuard origin;

    public TemporaryWorkspaceController(TemporaryWorkspaceService service, CollaborationOriginGuard origin) {
        this.service = service;
        this.origin = origin;
    }

    @GetMapping("/api/collaboration/me/workspace-capabilities")
    @Operation(operationId = "getCollaborationWorkspaceCapabilities")
    public ResponseEntity<ApiResponse<TemporaryWorkspaceDtos.TemporaryWorkspaceCapabilities>> capabilities(
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String cookie) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.capabilities(cookie)));
    }

    @PostMapping("/api/collaboration/temporary-workspaces")
    @Operation(operationId = "createCollaborationTemporaryWorkspace")
    public ResponseEntity<ApiResponse<TemporaryWorkspaceDtos.TemporaryWorkspaceCreateResult>> create(
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String cookie,
        @RequestHeader(name = "Origin", required = false) String requestOrigin,
        @RequestHeader(name = CollaborationWebAuthController.CSRF_HEADER, required = false) String csrf,
        @RequestHeader(name = "Idempotency-Key", required = false) String key,
        @Valid @RequestBody TemporaryWorkspaceDtos.TemporaryWorkspaceCreateRequest request) {
        origin.requireExact(requestOrigin);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.create(cookie, csrf, key, request)));
    }

    @GetMapping("/api/collaboration/temporary-workspaces/employee-candidates")
    @Operation(operationId = "listTemporaryWorkspaceEmployeeCandidates")
    public ResponseEntity<ApiResponse<List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee>>> candidates(
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String cookie,
        @RequestParam(defaultValue = "") String query, @RequestParam(defaultValue = "30") int limit) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.candidates(cookie, query, limit)));
    }

    @GetMapping("/api/collaboration/temporary-workspaces/{projectId}")
    @Operation(operationId = "getTemporaryWorkspace")
    public ResponseEntity<ApiResponse<TemporaryWorkspaceDtos.TemporaryWorkspace>> read(
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String cookie,
        @PathVariable Long projectId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.read(cookie, projectId)));
    }

    @GetMapping("/api/collaboration/temporary-workspaces/{projectId}/members")
    @Operation(operationId = "listTemporaryWorkspaceMembers")
    public ResponseEntity<ApiResponse<List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee>>> members(
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String cookie,
        @PathVariable Long projectId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.members(cookie, projectId)));
    }

    @PutMapping("/api/collaboration/temporary-workspaces/{projectId}/members/{userId}")
    @Operation(operationId = "assignTemporaryWorkspaceMember")
    public ResponseEntity<ApiResponse<List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee>>> invite(
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String cookie,
        @RequestHeader(name = "Origin", required = false) String requestOrigin,
        @RequestHeader(name = CollaborationWebAuthController.CSRF_HEADER, required = false) String csrf,
        @PathVariable Long projectId, @PathVariable Long userId) {
        origin.requireExact(requestOrigin);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.setMember(cookie, csrf, projectId, userId, true)));
    }

    @DeleteMapping("/api/collaboration/temporary-workspaces/{projectId}/members/{userId}")
    @Operation(operationId = "removeTemporaryWorkspaceMember")
    public ResponseEntity<ApiResponse<List<TemporaryWorkspaceDtos.TemporaryWorkspaceEmployee>>> remove(
        @CookieValue(name = CollaborationWebAuthController.LOBBY_COOKIE, required = false) String cookie,
        @RequestHeader(name = "Origin", required = false) String requestOrigin,
        @RequestHeader(name = CollaborationWebAuthController.CSRF_HEADER, required = false) String csrf,
        @PathVariable Long projectId, @PathVariable Long userId) {
        origin.requireExact(requestOrigin);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.setMember(cookie, csrf, projectId, userId, false)));
    }
}
