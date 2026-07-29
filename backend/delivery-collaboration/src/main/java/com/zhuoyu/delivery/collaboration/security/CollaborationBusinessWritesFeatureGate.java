package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public final class CollaborationBusinessWritesFeatureGate {

    private final boolean enabled;

    public CollaborationBusinessWritesFeatureGate(boolean enabled) {
        this.enabled = enabled;
    }

    public void requireEnabled() {
        if (!enabled) {
            throw new BusinessException(
                "FEATURE_DISABLED",
                "项目经营信息请在 DataHub 中管理",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
