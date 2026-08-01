package com.zhuoyu.delivery.core.user.dto;

import java.time.Instant;
import java.util.List;

public record EmployeeDetailResponse(
    Long userId,
    String username,
    String phoneNumber,
    String displayName,
    String departmentName,
    String status,
    Instant lastLoginAt,
    Instant createdAt,
    Instant updatedAt,
    List<EmployeeProjectRoleAssignment> projectRoles,
    List<String> systemRoleCodes,
    List<String> directSystemRoleCodes
) {
    public EmployeeDetailResponse {
        projectRoles = projectRoles == null ? List.of() : List.copyOf(projectRoles);
        systemRoleCodes = systemRoleCodes == null ? List.of() : List.copyOf(systemRoleCodes);
        directSystemRoleCodes = directSystemRoleCodes == null
            ? List.of()
            : List.copyOf(directSystemRoleCodes);
    }

    public EmployeeDetailResponse(
        Long userId,
        String username,
        String phoneNumber,
        String displayName,
        String departmentName,
        String status,
        Instant lastLoginAt,
        Instant createdAt,
        Instant updatedAt,
        List<EmployeeProjectRoleAssignment> projectRoles
    ) {
        this(
            userId,
            username,
            phoneNumber,
            displayName,
            departmentName,
            status,
            lastLoginAt,
            createdAt,
            updatedAt,
            projectRoles,
            List.of(),
            List.of()
        );
    }

    public EmployeeDetailResponse(
        Long userId,
        String username,
        String phoneNumber,
        String displayName,
        String departmentName,
        String status,
        Instant lastLoginAt,
        Instant createdAt,
        Instant updatedAt,
        List<EmployeeProjectRoleAssignment> projectRoles,
        List<String> systemRoleCodes
    ) {
        this(
            userId,
            username,
            phoneNumber,
            displayName,
            departmentName,
            status,
            lastLoginAt,
            createdAt,
            updatedAt,
            projectRoles,
            systemRoleCodes,
            List.of()
        );
    }
}
