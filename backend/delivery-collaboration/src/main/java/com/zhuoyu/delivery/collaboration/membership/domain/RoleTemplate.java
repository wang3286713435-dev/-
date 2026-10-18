package com.zhuoyu.delivery.collaboration.membership.domain;

import java.util.List;

public record RoleTemplate(
    SystemRoleCode code,
    String description,
    List<ProjectPermission> permissions
) {

    public RoleTemplate {
        permissions = List.copyOf(permissions);
    }

    public String name() {
        return code.displayName();
    }
}
