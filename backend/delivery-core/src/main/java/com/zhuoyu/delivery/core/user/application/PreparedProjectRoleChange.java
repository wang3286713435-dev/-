package com.zhuoyu.delivery.core.user.application;

import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleItem;
import java.util.List;

public record PreparedProjectRoleChange(
    Long targetUserId,
    long targetAuthVersion,
    List<EmployeeProjectRoleItem> assignments,
    String requestDigest,
    AuthorizationChangeSummary summary
) {
    public PreparedProjectRoleChange {
        assignments = assignments == null ? List.of() : List.copyOf(assignments);
    }
}
