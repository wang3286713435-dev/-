package com.zhuoyu.delivery.core.rbac.domain;

import java.util.List;

public record ScopedPermissionGrant(
    String code,
    String name,
    List<String> dataScopes
) {
    public ScopedPermissionGrant {
        dataScopes = dataScopes == null ? List.of() : List.copyOf(dataScopes);
    }
}
