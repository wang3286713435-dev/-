package com.zhuoyu.delivery.core.user.dto;

import java.util.List;

public record AuthorizationChangeSummary(
    String changeType,
    Long targetUserId,
    String targetDisplayName,
    int projectCount,
    int roleAssignmentCount,
    List<String> roleCodes
) {
    public AuthorizationChangeSummary {
        roleCodes = roleCodes == null ? List.of() : List.copyOf(roleCodes);
    }
}
