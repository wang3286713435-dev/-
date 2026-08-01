package com.zhuoyu.delivery.core.rbac.application;

public interface AuthorizationGateway {

    AuthorizationDecision authorize(
        Long userId,
        Long projectId,
        String permissionCode,
        String requestedDataScope
    );
}
