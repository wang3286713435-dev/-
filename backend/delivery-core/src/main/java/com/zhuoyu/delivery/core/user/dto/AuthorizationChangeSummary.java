package com.zhuoyu.delivery.core.user.dto;

import java.util.List;

public record AuthorizationChangeSummary(
    String changeType,
    Long targetUserId,
    String targetDisplayName,
    int projectCount,
    int roleAssignmentCount,
    List<String> roleCodes,
    String targetType,
    Long targetOrganizationUnitId,
    Integer affectedUserCount,
    Boolean managementEnabled
) {
    public AuthorizationChangeSummary(
        String changeType,
        Long targetUserId,
        String targetDisplayName,
        int projectCount,
        int roleAssignmentCount,
        List<String> roleCodes
    ) {
        this(
            changeType,
            targetUserId,
            targetDisplayName,
            projectCount,
            roleAssignmentCount,
            roleCodes,
            "USER",
            null,
            null,
            null
        );
    }

    public AuthorizationChangeSummary {
        roleCodes = roleCodes == null ? List.of() : List.copyOf(roleCodes);
        targetType = targetType == null || targetType.isBlank() ? "USER" : targetType;
    }
}
