package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public final class CollaborationAssetShareFeatureGate {

    private final boolean enabled;

    public CollaborationAssetShareFeatureGate(boolean enabled) {
        this.enabled = enabled;
    }

    public void requireEnabled() {
        if (!enabled) {
            throw new BusinessException(
                "FEATURE_DISABLED",
                "协同资源分享尚未开放",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
