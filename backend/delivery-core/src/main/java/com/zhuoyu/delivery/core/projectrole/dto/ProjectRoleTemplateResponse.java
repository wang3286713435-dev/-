package com.zhuoyu.delivery.core.projectrole.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record ProjectRoleTemplateResponse(
    String code,
    String name,
    String description,
    String type,
    String status,
    @JsonProperty("protected") boolean protectedTemplate,
    int sortOrder,
    List<ProjectRolePermissionResponse> permissions,
    long assignmentCount,
    long rowVersion
) {
    public ProjectRoleTemplateResponse {
        permissions = permissions == null ? List.of() : List.copyOf(permissions);
    }

    public ProjectRoleTemplateResponse(
        String code,
        String name,
        String description,
        String type,
        String status,
        boolean protectedTemplate,
        int sortOrder,
        List<ProjectRolePermissionResponse> permissions,
        long assignmentCount
    ) {
        this(
            code,
            name,
            description,
            type,
            status,
            protectedTemplate,
            sortOrder,
            permissions,
            assignmentCount,
            1L
        );
    }
}
