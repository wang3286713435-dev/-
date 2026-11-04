package com.zhuoyu.delivery.core.rbac.application;

import com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant;
import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface AuthorizationGateway {

    default boolean usesSimpleProjectMembership() { return false; }

    AuthorizationDecision authorize(
        Long userId,
        Long projectId,
        String permissionCode,
        String requestedDataScope
    );

    boolean isAllowed(
        Long userId,
        Long projectId,
        String permissionCode,
        String requestedDataScope
    );

    void requireAllowed(
        Long userId,
        Long projectId,
        String permissionCode,
        String requestedDataScope
    );

    Set<Long> listAllowedProjectIds(
        Long userId,
        Collection<Long> projectIds,
        String permissionCode,
        String requestedDataScope
    );

    Set<Long> listAllowedUserIds(
        Long projectId,
        Collection<Long> userIds,
        String permissionCode,
        String requestedDataScope
    );

    List<ScopedPermissionGrant> listEffectivePermissions(Long userId, Long projectId);
}
