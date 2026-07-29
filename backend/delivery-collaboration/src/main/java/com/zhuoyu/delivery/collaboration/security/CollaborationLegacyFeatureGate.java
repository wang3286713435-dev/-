package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class CollaborationLegacyFeatureGate {

    private final boolean bimLwRetryEnabled;

    public CollaborationLegacyFeatureGate(boolean bimLwRetryEnabled) {
        this.bimLwRetryEnabled = bimLwRetryEnabled;
    }

    public void requireBimLwRetryEnabled() {
        if (!bimLwRetryEnabled) {
            throw new BusinessException(
                "FEATURE_DISABLED",
                "当前功能未开放",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
