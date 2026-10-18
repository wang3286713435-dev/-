package com.zhuoyu.delivery.mobile.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.mobile.auth.MobileSessionProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class MobileProductionSafetyValidatorTest {

    @Test
    void rejectsAChildSwitchWhenTheMasterSwitchIsOff() {
        MobileFeatureProperties features = new MobileFeatureProperties();
        features.getRegistration().setEnabled(true);

        assertThatThrownBy(() -> validator(new MockEnvironment(), features, validSessions(), validIdentity()).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("delivery.mobile.enabled");
    }

    @Test
    void productionRejectsDefaultSecretsAndUnsafeSessionTtls() {
        MobileFeatureProperties features = enabledFeatures();
        MobileSessionProperties sessions = validSessions();
        sessions.setAccessTokenTtl(Duration.ofHours(2));

        assertThatThrownBy(() -> validator(
            new MockEnvironment().withProperty("spring.profiles.active", "prod"),
            features,
            sessions,
            validIdentity()
        ).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("access-token-ttl");

        assertThatThrownBy(() -> validator(
            new MockEnvironment().withProperty("spring.profiles.active", "prod"),
            features,
            validSessions(),
            new CollaborationIdentityProperties()
        ).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("wechat");
    }

    @Test
    void productionAcceptsExplicitNonDefaultCredentialsAndBoundedTtls() {
        assertThatCode(() -> new MobileProductionSafetyValidator(
            new MockEnvironment().withProperty("spring.profiles.active", "production"),
            enabledFeatures(),
            validSessions(),
            validIdentity(),
            "a-production-jwt-secret-that-is-unique-and-long",
            "database-password-from-secret-manager",
            true,
            "mobile-minio-access",
            "mobile-minio-secret-from-secret-manager"
        ).validate()).doesNotThrowAnyException();
    }

    @Test
    void productionRejectsTheDevelopmentPasswordLoginSwitch() {
        MobileFeatureProperties features = new MobileFeatureProperties();
        features.getDevelopmentPasswordLogin().setEnabled(true);

        assertThatThrownBy(() -> validator(
            new MockEnvironment().withProperty("spring.profiles.active", "production"),
            features,
            validSessions(),
            validIdentity()
        ).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("delivery.mobile.development-password-login.enabled");
    }

    @Test
    void preprodRejectsTheDevelopmentPasswordLoginSwitch() {
        MobileFeatureProperties features = new MobileFeatureProperties();
        features.getDevelopmentPasswordLogin().setEnabled(true);

        assertThatThrownBy(() -> validator(
            new MockEnvironment().withProperty("spring.profiles.active", "preprod"),
            features,
            validSessions(),
            validIdentity()
        ).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("delivery.mobile.development-password-login.enabled");
    }

    private MobileProductionSafetyValidator validator(
        MockEnvironment environment,
        MobileFeatureProperties features,
        MobileSessionProperties sessions,
        CollaborationIdentityProperties identity
    ) {
        return new MobileProductionSafetyValidator(
            environment,
            features,
            sessions,
            identity,
            "delivery-platform-phase1-secret-key-change-me-2026",
            "delivery123",
            true,
            "minioadmin",
            "minioadmin123"
        );
    }

    private MobileFeatureProperties enabledFeatures() {
        MobileFeatureProperties features = new MobileFeatureProperties();
        features.setEnabled(true);
        features.getRegistration().setEnabled(true);
        features.getUpload().setEnabled(true);
        features.getViewer().setEnabled(true);
        return features;
    }

    private MobileSessionProperties validSessions() {
        MobileSessionProperties sessions = new MobileSessionProperties();
        sessions.setAccessTokenTtl(Duration.ofMinutes(15));
        sessions.setRefreshTokenTtl(Duration.ofDays(30));
        return sessions;
    }

    private CollaborationIdentityProperties validIdentity() {
        CollaborationIdentityProperties identity = new CollaborationIdentityProperties();
        identity.setSubjectPepper("a-production-pepper-at-least-32-characters-long");
        identity.getWechat().setAppId("wx-production-app-id");
        identity.getWechat().setAppSecret("wechat-secret-from-secret-manager");
        return identity;
    }
}
