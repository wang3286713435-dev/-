package com.zhuoyu.delivery.collaboration.membership.domain;

import java.util.Objects;

public record ProjectPermission(
    String moduleCode,
    String actionCode,
    DataScope dataScope
) {

    public ProjectPermission {
        moduleCode = requireCode(moduleCode, "moduleCode");
        actionCode = requireCode(actionCode, "actionCode");
        Objects.requireNonNull(dataScope, "dataScope");
    }

    public boolean covers(ProjectPermission requested) {
        return moduleCode.equals(requested.moduleCode)
            && actionCode.equals(requested.actionCode)
            && dataScope.covers(requested.dataScope);
    }

    private static String requireCode(String value, String field) {
        Objects.requireNonNull(value, field);
        String normalized = value.trim().toUpperCase();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
