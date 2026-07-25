package com.zhuoyu.delivery.core.user.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record EmployeeProjectRoleItem(
    @NotNull(message = "请选择项目")
    Long projectId,

    List<String> roleCodes,

    String roleCode
) {
    public EmployeeProjectRoleItem(Long projectId, String roleCode) {
        this(projectId, List.of(), roleCode);
    }

    public EmployeeProjectRoleItem {
        roleCodes = roleCodes == null ? List.of() : List.copyOf(roleCodes);
    }

    @JsonIgnore
    public List<String> requestedRoleCodes() {
        if (!roleCodes.isEmpty()) {
            return roleCodes;
        }
        return roleCode == null || roleCode.isBlank() ? List.of() : List.of(roleCode);
    }
}
