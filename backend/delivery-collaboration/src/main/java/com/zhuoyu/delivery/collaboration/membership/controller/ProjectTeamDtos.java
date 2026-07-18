package com.zhuoyu.delivery.collaboration.membership.controller;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectUnit;
import com.zhuoyu.delivery.collaboration.portal.PortalDtos;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class ProjectTeamDtos {

    private ProjectTeamDtos() {
    }

    public record UpdateMemberUnitRequest(
        @Positive(message = "unitId 无效") Long unitId
    ) {
    }

    public record ReplaceMemberRolesRequest(
        @NotNull(message = "roleIds 不能为空")
        List<@NotNull(message = "roleId 不能为空") @Positive(message = "roleId 无效") Long> roleIds,
        @NotBlank(message = "变更原因不能为空")
        @Size(max = 256, message = "变更原因不能超过 256 个字符")
        String changeReason
    ) {
    }

    public record ChangeReasonRequest(
        @NotBlank(message = "变更原因不能为空")
        @Size(max = 256, message = "变更原因不能超过 256 个字符")
        String changeReason
    ) {
    }

    public record RolePermissionRequest(
        @NotBlank(message = "权限模块不能为空")
        @Size(max = 64, message = "权限模块过长")
        String module,
        @NotBlank(message = "权限动作不能为空")
        @Size(max = 64, message = "权限动作过长")
        String action,
        @NotNull(message = "权限范围不能为空")
        DataScope dataScope
    ) {

        ProjectPermission toDomain() {
            return new ProjectPermission(module, action, dataScope);
        }
    }

    public record CreateRoleRequest(
        @NotBlank(message = "角色名称不能为空")
        @Size(max = 128, message = "角色名称不能超过 128 个字符")
        String roleName,
        @Size(max = 512, message = "角色说明不能超过 512 个字符")
        String description,
        @NotEmpty(message = "自定义角色至少需要一项权限")
        List<@Valid RolePermissionRequest> permissions
    ) {

        List<ProjectPermission> domainPermissions() {
            return permissions.stream().map(RolePermissionRequest::toDomain).toList();
        }
    }

    public record UpdateRoleRequest(
        @NotBlank(message = "角色名称不能为空")
        @Size(max = 128, message = "角色名称不能超过 128 个字符")
        String roleName,
        @Size(max = 512, message = "角色说明不能超过 512 个字符")
        String description,
        @NotEmpty(message = "自定义角色至少需要一项权限")
        List<@Valid RolePermissionRequest> permissions,
        @NotBlank(message = "变更原因不能为空")
        @Size(max = 256, message = "变更原因不能超过 256 个字符")
        String changeReason
    ) {

        List<ProjectPermission> domainPermissions() {
            return permissions.stream().map(RolePermissionRequest::toDomain).toList();
        }
    }

    public record CreateUnitRequest(
        @NotBlank(message = "单位名称不能为空")
        @Size(max = 255, message = "单位名称不能超过 255 个字符")
        String unitName,
        String unitType
    ) {
    }

    public record UpdateUnitRequest(
        @NotBlank(message = "单位名称不能为空")
        @Size(max = 255, message = "单位名称不能超过 255 个字符")
        String unitName,
        @NotBlank(message = "单位类型不能为空")
        String unitType
    ) {
    }

    public record MemberResponse(
        Long memberId,
        Long userId,
        String displayName,
        String phoneMasked,
        String memberType,
        Long unitId,
        String unitName,
        List<Long> roleIds,
        List<String> roleNames,
        String status,
        Long authVersion
    ) {

        static MemberResponse from(PortalDtos.ProjectMember member) {
            return new MemberResponse(
                member.memberId(),
                member.userId(),
                member.displayName(),
                member.phoneMasked(),
                member.memberType(),
                member.unitId(),
                member.unitName(),
                member.roleIds(),
                member.roleNames(),
                member.status(),
                member.authVersion()
            );
        }
    }

    public record RolePermissionResponse(
        String module,
        String action,
        String dataScope
    ) {

        static RolePermissionResponse from(ProjectPermission permission) {
            return new RolePermissionResponse(
                permission.moduleCode(),
                permission.actionCode(),
                permission.dataScope().name()
            );
        }
    }

    public record RoleResponse(
        Long roleId,
        String roleCode,
        String roleName,
        String description,
        String roleType,
        String status,
        boolean builtIn,
        List<RolePermissionResponse> permissions
    ) {

        static RoleResponse from(ProjectRole role, List<ProjectPermission> permissions) {
            return new RoleResponse(
                role.id(),
                role.code(),
                role.name(),
                role.description(),
                role.type().name(),
                role.status().name(),
                role.type() == ProjectRole.Type.SYSTEM,
                permissions.stream().map(RolePermissionResponse::from).toList()
            );
        }
    }

    public record UnitResponse(
        Long unitId,
        String unitName,
        String unitType,
        String status
    ) {

        static UnitResponse from(ProjectUnit unit) {
            return new UnitResponse(
                unit.id(),
                unit.name(),
                unit.type().name(),
                unit.status().name()
            );
        }
    }
}
