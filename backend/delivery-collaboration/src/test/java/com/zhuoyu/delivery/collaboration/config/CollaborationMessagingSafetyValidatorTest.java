package com.zhuoyu.delivery.collaboration.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class CollaborationMessagingSafetyValidatorTest {

    @Test
    void disabledMessagingDoesNotRequireCandidateSecrets() {
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();

        assertThatCode(() -> new CollaborationMessagingSafetyValidator(properties).afterPropertiesSet())
            .doesNotThrowAnyException();
    }

    @Test
    void enabledMessagingFailsFastWithoutIndependentCursorSecretAndVersion() {
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
        properties.setEnabled(true);

        assertThatThrownBy(() -> new CollaborationMessagingSafetyValidator(properties).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("cursor-secret");

        properties.setCursorSecret("candidate-messaging-cursor-secret-32-bytes");
        properties.setCursorVersion("");
        assertThatThrownBy(() -> new CollaborationMessagingSafetyValidator(properties).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("cursor-version");
    }

    @Test
    void enabledMessagingAcceptsDedicatedCandidateConfiguration() {
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
        properties.setEnabled(true);
        properties.setCursorSecret("candidate-messaging-cursor-secret-32-bytes");
        properties.setCursorVersion("v1");

        assertThatCode(() -> new CollaborationMessagingSafetyValidator(properties).afterPropertiesSet())
            .doesNotThrowAnyException();
    }
}
