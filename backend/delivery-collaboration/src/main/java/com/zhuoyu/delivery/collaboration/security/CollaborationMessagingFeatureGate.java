package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class CollaborationMessagingFeatureGate {

    private final CollaborationMessagingProperties properties;

    public CollaborationMessagingFeatureGate(CollaborationMessagingProperties properties) {
        this.properties = properties;
    }

    public void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new BusinessException(
                "FEATURE_DISABLED",
                "协同消息功能尚未开放",
                HttpStatus.NOT_FOUND
            );
        }
    }

    public boolean isEnabled() {
        return properties.isEnabled();
    }
}
