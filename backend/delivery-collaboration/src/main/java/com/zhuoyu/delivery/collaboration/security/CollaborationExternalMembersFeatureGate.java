package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public final class CollaborationExternalMembersFeatureGate {

    private final boolean enabled;

    public CollaborationExternalMembersFeatureGate(boolean enabled) {
        this.enabled = enabled;
    }

    public void requireEnabled() {
        if (!enabled) {
            throw new BusinessException(
                "FEATURE_DISABLED",
                "当前功能未开放",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
