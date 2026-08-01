package com.zhuoyu.delivery.core.user.dto;

import java.util.List;

public record EmployeeAuthorizationExceptionsResponse(
    Long userId,
    long authVersion,
    List<EmployeeProjectDenialResponse> projectDenials,
    List<EmployeePermissionDenialResponse> permissionDenials
) {
    public EmployeeAuthorizationExceptionsResponse {
        projectDenials = projectDenials == null ? List.of() : List.copyOf(projectDenials);
        permissionDenials = permissionDenials == null ? List.of() : List.copyOf(permissionDenials);
    }
}
