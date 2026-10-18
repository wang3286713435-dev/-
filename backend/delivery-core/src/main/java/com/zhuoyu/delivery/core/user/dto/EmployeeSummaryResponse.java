package com.zhuoyu.delivery.core.user.dto;

import java.time.Instant;
import java.util.List;

public record EmployeeSummaryResponse(
    Long userId,
    String username,
    String phoneNumber,
    String displayName,
    String departmentName,
    String status,
    Integer projectCount,
    Integer projectRoleCount,
    List<String> systemRoleCodes,
    List<String> directSystemRoleCodes,
    Instant lastLoginAt,
    Instant createdAt,
    Instant updatedAt
) {
    public EmployeeSummaryResponse {
        systemRoleCodes = systemRoleCodes == null ? List.of() : List.copyOf(systemRoleCodes);
        directSystemRoleCodes = directSystemRoleCodes == null
            ? List.of()
            : List.copyOf(directSystemRoleCodes);
    }
}
