package com.zhuoyu.delivery.collaboration.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class CollaborationOriginGuardTest {

    @Test
    void acceptsOnlyTheExactConfiguredCollaborationOrigin() {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setPublicBaseUrl("https://collab.zhuoyusmart.top/launch");
        var guard = new CollaborationOriginGuard(properties);

        assertThatCode(() -> guard.requireExact("https://collab.zhuoyusmart.top"))
            .doesNotThrowAnyException();
        assertInvalid(() -> guard.requireExact(null));
        assertInvalid(() -> guard.requireExact("https://datahub.zhuoyusmart.top"));
        assertInvalid(() -> guard.requireExact("https://collab.zhuoyusmart.top.evil.example"));
        assertInvalid(() -> guard.requireExact("https://collab.zhuoyusmart.top/"));
    }

    private void assertInvalid(Runnable action) {
        assertThatThrownBy(action::run)
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_ORIGIN_INVALID");
    }
}
