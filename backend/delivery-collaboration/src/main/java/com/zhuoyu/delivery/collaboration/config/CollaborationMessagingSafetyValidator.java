package com.zhuoyu.delivery.collaboration.config;

import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

@Component
public class CollaborationMessagingSafetyValidator implements InitializingBean {

    private final CollaborationMessagingProperties properties;

    public CollaborationMessagingSafetyValidator(CollaborationMessagingProperties properties) {
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        if (!properties.isEnabled()) {
            return;
        }
        String secret = properties.getCursorSecret();
        String version = properties.getCursorVersion();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException(
                "delivery.collaboration.messaging.cursor-secret must contain at least 32 bytes"
            );
        }
        if (version == null || !version.matches("[A-Za-z0-9._-]{1,16}")) {
            throw new IllegalStateException(
                "delivery.collaboration.messaging.cursor-version is invalid"
            );
        }
        if (properties.getMessagesPerMinute() <= 0
            || properties.getMessagesPerTenSeconds() <= 0) {
            throw new IllegalStateException("collaboration messaging rate limits must be positive");
        }
    }
}
