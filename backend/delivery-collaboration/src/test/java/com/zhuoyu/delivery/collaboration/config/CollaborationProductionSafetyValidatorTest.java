package com.zhuoyu.delivery.collaboration.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class CollaborationProductionSafetyValidatorTest {

    @Test
    void productionRejectsTheLegacyWorkspaceHeader() {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setLegacyWorkspaceHeaderEnabled(true);

        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            new MockEnvironment().withProperty("spring.profiles.active", "production"),
            properties
        ).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("legacy-workspace-header-enabled");
    }

    @Test
    void preprodAcceptsCookieOnlyWorkspaceAuthorization() {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setLegacyWorkspaceHeaderEnabled(false);

        assertThatCode(() -> new CollaborationProductionSafetyValidator(
            new MockEnvironment().withProperty("spring.profiles.active", "preprod"),
            properties
        ).validate()).doesNotThrowAnyException();
    }

    @Test
    void productionRequiresHttpsAndSecureCookies() {
        CollaborationProperties properties = productionSafeProperties();
        properties.setViewerCookieSecure(false);

        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            new MockEnvironment().withProperty("spring.profiles.active", "production"),
            properties
        ).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("viewer-cookie-secure");

        properties.setViewerCookieSecure(true);
        properties.setPublicBaseUrl("http://collab.example.test");
        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            new MockEnvironment().withProperty("spring.profiles.active", "production"),
            properties
        ).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("public-base-url");
    }

    @Test
    void preprodAllowsPlainCookieOnlyOnLoopback() {
        CollaborationProperties loopback = productionSafeProperties();
        loopback.setPublicBaseUrl("http://127.0.0.1:15174");
        loopback.setViewerCookieSecure(false);

        assertThatCode(() -> new CollaborationProductionSafetyValidator(
            new MockEnvironment().withProperty("spring.profiles.active", "preprod"),
            loopback
        ).validate()).doesNotThrowAnyException();

        CollaborationProperties remote = productionSafeProperties();
        remote.setPublicBaseUrl("http://collab.example.test");
        remote.setViewerCookieSecure(false);
        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            new MockEnvironment().withProperty("spring.profiles.active", "preprod"),
            remote
        ).validate())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("loopback");
    }

    @Test
    void productionAllowsUnifiedFileTickets() {
        CollaborationProperties properties = productionSafeProperties();
        properties.setAssetShareEnabled(true);
        assertThatCode(() -> new CollaborationProductionSafetyValidator(
            new MockEnvironment().withProperty("spring.profiles.active", "production"),
            properties
        ).validate()).doesNotThrowAnyException();
    }

    @Test
    void productionRejectsEveryLegacyBimWorkerFlag() {
        CollaborationProperties properties = productionSafeProperties();

        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            productionEnvironment("bim-lw.retry.enabled"),
            properties
        ).validate()).hasMessageContaining("bim-lw.retry.enabled");
        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            productionEnvironment("bim-lw.worker.enabled"),
            properties
        ).validate()).hasMessageContaining("bim-lw.worker.enabled");
        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            productionEnvironment("delivery.bim-lw.retry.enabled"),
            properties
        ).validate()).hasMessageContaining("delivery.bim-lw.retry.enabled");
        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            productionEnvironment("delivery.bim-lw.worker.enabled"),
            properties
        ).validate()).hasMessageContaining("delivery.bim-lw.worker.enabled");
        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            productionEnvironment("delivery.bim-lw.activation.retry"),
            properties
        ).validate()).hasMessageContaining("delivery.bim-lw.activation.retry");
        assertThatThrownBy(() -> new CollaborationProductionSafetyValidator(
            productionEnvironment("delivery.bim-lw.activation.worker"),
            properties
        ).validate()).hasMessageContaining("delivery.bim-lw.activation.worker");
    }

    @Test
    void developmentMayTemporarilyKeepTheLegacyHeaderDuringMigration() {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setLegacyWorkspaceHeaderEnabled(true);

        assertThatCode(() -> new CollaborationProductionSafetyValidator(
            new MockEnvironment(),
            properties
        ).validate()).doesNotThrowAnyException();
    }

    private static CollaborationProperties productionSafeProperties() {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setLegacyWorkspaceHeaderEnabled(false);
        properties.setAssetShareEnabled(false);
        return properties;
    }

    private static MockEnvironment productionEnvironment(String enabledProperty) {
        return new MockEnvironment()
            .withProperty("spring.profiles.active", "production")
            .withProperty(enabledProperty, "true");
    }
}
