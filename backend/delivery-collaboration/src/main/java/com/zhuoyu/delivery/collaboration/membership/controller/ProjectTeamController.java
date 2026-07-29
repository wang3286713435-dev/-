package com.zhuoyu.delivery.collaboration.membership.controller;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamManagementService;
import com.zhuoyu.delivery.collaboration.portal.JdbcCollaborationPortalRepository;
import com.zhuoyu.delivery.collaboration.security.CollaborationTeamManagementFeatureGate;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.validation.Valid;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProjectTeamController {

    private static final String DEFAULT_UNIT_TYPE = "OTHER";

    private final CollaborationApplicationService collaborationService;
    private final ProjectTeamManagementService managementService;
    private final JdbcCollaborationPortalRepository portalRepository;
    private final CollaborationTeamManagementFeatureGate featureGate;

    public ProjectTeamController(
        CollaborationApplicationService collaborationService,
        ProjectTeamManagementService managementService,
        JdbcCollaborationPortalRepository portalRepository,
        CollaborationProperties properties
    ) {
        this.collaborationService = collaborationService;
        this.managementService = managementService;
        this.portalRepository = portalRepository;
        this.featureGate = new CollaborationTeamManagementFeatureGate(
            properties.isTeamManagementEnabled()
        );
    }

    @PatchMapping("/api/collaboration/projects/{projectId}/members/{memberId}")
    public ResponseEntity<ApiResponse<ProjectTeamDtos.MemberResponse>> updateMemberUnit(
        @PathVariable Long projectId,
        @PathVariable Long memberId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody ProjectTeamDtos.UpdateMemberUnitRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        managementService.updateMemberUnit(actorUserId, projectId, memberId, request.unitId());
        return success(currentMember(projectId, memberId));
    }

    @PutMapping("/api/collaboration/projects/{projectId}/members/{memberId}/roles")
    public ResponseEntity<ApiResponse<ProjectTeamDtos.MemberResponse>> replaceMemberRoles(
        @PathVariable Long projectId,
        @PathVariable Long memberId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody ProjectTeamDtos.ReplaceMemberRolesRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        managementService.replaceMemberRoles(
            actorUserId,
            projectId,
            memberId,
            request.roleIds(),
            request.changeReason()
        );
        return success(currentMember(projectId, memberId));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/members/{memberId}:disable")
    public ResponseEntity<ApiResponse<Void>> disableMember(
        @PathVariable Long projectId,
        @PathVariable Long memberId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody ProjectTeamDtos.ChangeReasonRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        managementService.disableMember(actorUserId, projectId, memberId, request.changeReason());
        return success();
    }

    @PostMapping("/api/collaboration/projects/{projectId}/roles")
    public ResponseEntity<ApiResponse<ProjectTeamDtos.RoleResponse>> createRole(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody ProjectTeamDtos.CreateRoleRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        var permissions = request.domainPermissions();
        var role = managementService.createCustomRole(
            actorUserId,
            projectId,
            request.roleName(),
            request.description(),
            permissions
        );
        return success(ProjectTeamDtos.RoleResponse.from(role, permissions));
    }

    @PatchMapping("/api/collaboration/projects/{projectId}/roles/{roleId}")
    public ResponseEntity<ApiResponse<ProjectTeamDtos.RoleResponse>> updateRole(
        @PathVariable Long projectId,
        @PathVariable Long roleId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody ProjectTeamDtos.UpdateRoleRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        var permissions = request.domainPermissions();
        var role = managementService.updateCustomRole(
            actorUserId,
            projectId,
            roleId,
            request.roleName(),
            request.description(),
            permissions,
            request.changeReason()
        );
        return success(ProjectTeamDtos.RoleResponse.from(role, permissions));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/roles/{roleId}:disable")
    public ResponseEntity<ApiResponse<Void>> disableRole(
        @PathVariable Long projectId,
        @PathVariable Long roleId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody ProjectTeamDtos.ChangeReasonRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        managementService.disableCustomRole(actorUserId, projectId, roleId, request.changeReason());
        return success();
    }

    @PostMapping("/api/collaboration/projects/{projectId}/units")
    public ResponseEntity<ApiResponse<ProjectTeamDtos.UnitResponse>> createUnit(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody ProjectTeamDtos.CreateUnitRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        String unitType = request.unitType() == null || request.unitType().isBlank()
            ? DEFAULT_UNIT_TYPE
            : request.unitType();
        var unit = managementService.createUnit(actorUserId, projectId, request.unitName(), unitType);
        return success(ProjectTeamDtos.UnitResponse.from(unit));
    }

    @PatchMapping("/api/collaboration/projects/{projectId}/units/{unitId}")
    public ResponseEntity<ApiResponse<ProjectTeamDtos.UnitResponse>> updateUnit(
        @PathVariable Long projectId,
        @PathVariable Long unitId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken,
        @Valid @RequestBody ProjectTeamDtos.UpdateUnitRequest request
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        var unit = managementService.updateUnit(
            actorUserId,
            projectId,
            unitId,
            request.unitName(),
            request.unitType()
        );
        return success(ProjectTeamDtos.UnitResponse.from(unit));
    }

    @PostMapping("/api/collaboration/projects/{projectId}/units/{unitId}:disable")
    public ResponseEntity<ApiResponse<Void>> disableUnit(
        @PathVariable Long projectId,
        @PathVariable Long unitId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        featureGate.requireEnabled();
        Long actorUserId = requireActor(projectId, workspaceToken);
        managementService.disableUnit(actorUserId, projectId, unitId);
        return success();
    }

    private Long requireActor(Long projectId, String workspaceToken) {
        return collaborationService.requireProjectAdminWorkspace(projectId, workspaceToken).userId();
    }

    private ProjectTeamDtos.MemberResponse currentMember(Long projectId, Long memberId) {
        return portalRepository.findProjectMembers(projectId).stream()
            .filter(member -> Objects.equals(member.memberId(), memberId))
            .findFirst()
            .map(ProjectTeamDtos.MemberResponse::from)
            .orElseThrow(ProjectTeamController::memberNotFound);
    }

    private static <T> ResponseEntity<ApiResponse<T>> success(T response) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(response));
    }

    private static ResponseEntity<ApiResponse<Void>> success() {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success());
    }

    private static BusinessException memberNotFound() {
        return new BusinessException(
            "COLLAB_MEMBER_NOT_FOUND",
            "当前项目成员不存在或已失效",
            HttpStatus.NOT_FOUND
        );
    }
}
