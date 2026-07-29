package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class CollaborationLegacyModelUploadFeatureGate {

    private final boolean enabled;

    public CollaborationLegacyModelUploadFeatureGate(boolean enabled) {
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
