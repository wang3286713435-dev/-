package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public final class CollaborationTeamManagementFeatureGate {

    private final boolean enabled;

    public CollaborationTeamManagementFeatureGate(boolean enabled) {
        this.enabled = enabled;
    }

    public void requireEnabled() {
        if (!enabled) {
            throw new BusinessException(
                "FEATURE_DISABLED",
                "员工、角色和项目权限请在 DataHub 中管理",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
