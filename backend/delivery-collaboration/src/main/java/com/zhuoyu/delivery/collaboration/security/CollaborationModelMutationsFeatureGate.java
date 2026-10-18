package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public final class CollaborationModelMutationsFeatureGate {

    private final boolean enabled;

    public CollaborationModelMutationsFeatureGate(boolean enabled) {
        this.enabled = enabled;
    }

    public void requireEnabled() {
        if (!enabled) {
            throw new BusinessException(
                "FEATURE_DISABLED",
                "模型管理写入尚未开放",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
