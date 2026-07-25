package com.zhuoyu.delivery.core.user.dto;

import com.zhuoyu.delivery.core.project.dto.ProjectSummaryResponse;
import java.time.Instant;
import java.util.List;

public record CurrentUserResponse(
    Long userId,
    String username,
    String displayName,
    String phoneNumber,
    String departmentName,
    Instant lastLoginAt,
    ProjectSummaryResponse currentProject,
    List<ProjectSummaryResponse> projects,
    List<String> permissions,
    List<MenuItemResponse> menus,
    List<String> systemRoleCodes
) {
    public CurrentUserResponse(
        Long userId,
        String username,
        String displayName,
        String phoneNumber,
        String departmentName,
        Instant lastLoginAt,
        ProjectSummaryResponse currentProject,
        List<ProjectSummaryResponse> projects,
        List<String> permissions,
        List<MenuItemResponse> menus
    ) {
        this(
            userId,
            username,
            displayName,
            phoneNumber,
            departmentName,
            lastLoginAt,
            currentProject,
            projects,
            permissions,
            menus,
            List.of()
        );
    }
}
