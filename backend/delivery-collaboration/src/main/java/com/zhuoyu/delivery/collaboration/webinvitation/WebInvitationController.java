package com.zhuoyu.delivery.collaboration.webinvitation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationExternalMembersFeatureGate;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Positive;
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
public class WebInvitationController {

    private final CollaborationApplicationService collaborationService;
    private final WebInvitationApplicationService invitationService;
    private final CollaborationExternalMembersFeatureGate featureGate;

    public WebInvitationController(
        CollaborationApplicationService collaborationService,
        WebInvitationApplicationService invitationService,
        CollaborationProperties properties
    ) {
        this.collaborationService = collaborationService;
        this.invitationService = invitationService;
        this.featureGate = new CollaborationExternalMembersFeatureGate(
            properties.isExternalMembersEnabled()
        );
    }

    @PostMapping("/api/collaboration/auth/web-invitations/preview")
    public ResponseEntity<ApiResponse<WebInvitationDtos.PreviewResponse>> preview(
        @Valid @RequestBody PreviewRequest request
    ) {
        featureGate.requireEnabled();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(invitationService.preview(request.activationId())));
    }

    @PostMapping("/api/collaboration/auth/web-invitations/activate")
    public ResponseEntity<ApiResponse<WebInvitationDtos.ActivationResponse>> activate(
        @Valid @RequestBody ActivateRequest request
    ) {
        featureGate.requireEnabled();
        var activation = new WebInvitationDtos.ActivationRequest(
            request.phoneNumber(),
            request.displayName(),
            request.password()
        );
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(invitationService.activate(request.activationId(), activation)));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/web-invitations")
    public ResponseEntity<ApiResponse<WebInvitationDtos.CreatedResponse>> create(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody CreateRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = collaborationService
            .requireProjectAdminWorkspace(projectId, workspaceToken)
            .userId();
        var command = new WebInvitationDtos.CreateRequest(
            request.inviteeName(),
            request.phoneNumber(),
            request.unitId(),
            request.roleId()
        );
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(invitationService.create(projectId, actorUserId, command)));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/web-invitations")
    public ResponseEntity<ApiResponse<List<WebInvitationDtos.ManagementResponse>>> list(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        Long actorUserId = collaborationService
            .requireProjectAdminWorkspace(projectId, workspaceToken)
            .userId();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(invitationService.list(projectId, actorUserId)));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/web-invitations/{invitationId}:revoke")
    public ResponseEntity<ApiResponse<Void>> revoke(
        @PathVariable Long projectId,
        @PathVariable Long invitationId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        Long actorUserId = collaborationService
            .requireProjectAdminWorkspace(projectId, workspaceToken)
            .userId();
        invitationService.revoke(projectId, actorUserId, invitationId);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success());
    }

    public record PreviewRequest(
        @NotBlank(message = "activationId 不能为空") String activationId
    ) {
    }

    public record ActivateRequest(
        @NotBlank(message = "activationId 不能为空") String activationId,
        @NotBlank(message = "手机号不能为空") String phoneNumber,
        @NotBlank(message = "展示名不能为空") String displayName,
        @NotBlank(message = "密码不能为空") String password
    ) {
    }

    public record CreateRequest(
        @NotBlank(message = "受邀人姓名不能为空") String inviteeName,
        @NotBlank(message = "手机号不能为空") String phoneNumber,
        @Positive(message = "unitId 无效") Long unitId,
        @NotNull(message = "roleId 不能为空") @Positive(message = "roleId 无效") Long roleId,
        @JsonProperty("expiresInHours")
        @Null(message = "邀请有效期由服务端固定为 24 小时") Integer forbiddenExpiresInHours,
        @JsonProperty("roleIds")
        @Null(message = "外部邀请只能选择一个 roleId") List<Long> forbiddenRoleIds
    ) {
    }
}
