package com.zhuoyu.delivery.core.user.application;

import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import java.util.List;

public record PreparedEmployeeSystemRoleChange(
    Long targetUserId,
    long targetAuthVersion,
    List<String> systemRoleCodes,
    String requestDigest,
    AuthorizationChangeSummary summary
) {
    public PreparedEmployeeSystemRoleChange {
        systemRoleCodes = systemRoleCodes == null ? List.of() : List.copyOf(systemRoleCodes);
    }
}
