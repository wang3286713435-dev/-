package com.zhuoyu.delivery.core.user.application;

import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import com.zhuoyu.delivery.core.user.dto.EmployeePermissionDenialItem;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectDenialItem;
import java.util.List;

public record PreparedEmployeeDenialChange(
    Long targetUserId,
    long targetAuthVersion,
    List<EmployeeProjectDenialItem> projectDenials,
    List<EmployeePermissionDenialItem> permissionDenials,
    String requestDigest,
    AuthorizationChangeSummary summary
) {
    public PreparedEmployeeDenialChange {
        projectDenials = projectDenials == null ? List.of() : List.copyOf(projectDenials);
        permissionDenials = permissionDenials == null ? List.of() : List.copyOf(permissionDenials);
    }
}
