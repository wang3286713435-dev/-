package com.zhuoyu.delivery.collaboration.portal;

import java.util.List;

public final class PortalDtos {

    private PortalDtos() {
    }

    public record ProjectSummary(
        Long projectId,
        String projectCode,
        String projectName,
        List<String> roleNames
    ) {
    }

    public record ProjectMember(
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
    }

    public record RolePermission(
        String module,
        String action,
        String dataScope
    ) {
    }

    public record ProjectRole(
        Long roleId,
        String roleCode,
        String roleName,
        String description,
        String roleType,
        String status,
        boolean builtIn,
        List<RolePermission> permissions
    ) {
    }

    public record ProjectUnit(
        Long unitId,
        String unitName,
        String unitType,
        String status
    ) {
    }
}
