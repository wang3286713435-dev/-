package com.zhuoyu.delivery.core.projectrole.application;

import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateChangeItem;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import java.util.List;
import java.util.Map;

public record PreparedProjectRoleTemplateChange(
    Long targetId,
    long targetVersion,
    ProjectRoleTemplateChangeItem change,
    Map<String, Long> permissionIds,
    List<Long> affectedUserIds,
    String requestDigest,
    AuthorizationChangeSummary summary
) {
    public PreparedProjectRoleTemplateChange {
        permissionIds = permissionIds == null ? Map.of() : Map.copyOf(permissionIds);
        affectedUserIds = affectedUserIds == null ? List.of() : List.copyOf(affectedUserIds);
    }
}
