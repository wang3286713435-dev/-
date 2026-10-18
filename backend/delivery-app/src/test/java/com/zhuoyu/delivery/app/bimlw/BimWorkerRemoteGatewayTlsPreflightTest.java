package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class BimWorkerRemoteGatewayTlsPreflightTest {

    @Test
    void productionFailsClosedWithoutMutualTls() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("production", "bim-worker-gateway");

        assertThatThrownBy(
            () -> new BimWorkerRemoteGatewayTlsPreflight(environment)
                .afterPropertiesSet()
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("server.ssl.enabled");
    }

    @Test
    void productionRequiresClientCertificateAndTrustMaterial() {
        MockEnvironment environment = dedicatedGatewayEnvironment()
            .withProperty("server.ssl.enabled", "true")
            .withProperty("server.ssl.client-auth", "need")
            .withProperty("server.ssl.key-store", "file:/run/secrets/server.p12");
        environment.setActiveProfiles("preprod", "bim-worker-gateway");

        assertThatThrownBy(
            () -> new BimWorkerRemoteGatewayTlsPreflight(environment)
                .afterPropertiesSet()
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("server.ssl.trust-store");
    }

    @Test
    void productionAcceptsAConfiguredSslBundle() {
        MockEnvironment environment = dedicatedGatewayEnvironment()
            .withProperty("server.ssl.enabled", "true")
            .withProperty("server.ssl.client-auth", "NEED")
            .withProperty("server.ssl.bundle", "bim-worker-mtls");
        environment.setActiveProfiles("production", "bim-worker-gateway");

        assertThatCode(
            () -> new BimWorkerRemoteGatewayTlsPreflight(environment)
                .afterPropertiesSet()
        ).doesNotThrowAnyException();
    }

    @Test
    void productionRejectsEnablingTheGatewayInsideTheBrowserJvm() {
        MockEnvironment environment = dedicatedGatewayEnvironment()
            .withProperty("server.ssl.enabled", "true")
            .withProperty("server.ssl.client-auth", "need")
            .withProperty("server.ssl.bundle", "bim-worker-mtls");
        environment.setActiveProfiles("production");

        assertThatThrownBy(
            () -> new BimWorkerRemoteGatewayTlsPreflight(environment)
                .afterPropertiesSet()
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("bim-worker-gateway profile");
    }

    @Test
    void productionRejectsTheBrowserPortOrAnyBackgroundWorker() {
        MockEnvironment browserPort = dedicatedGatewayEnvironment()
            .withProperty("server.port", "8080")
            .withProperty("server.ssl.enabled", "true")
            .withProperty("server.ssl.client-auth", "need")
            .withProperty("server.ssl.bundle", "bim-worker-mtls");
        browserPort.setActiveProfiles("production", "bim-worker-gateway");

        assertThatThrownBy(
            () -> new BimWorkerRemoteGatewayTlsPreflight(browserPort)
                .afterPropertiesSet()
        ).hasMessageContaining("server.port must not be 8080");

        MockEnvironment migrationsEnabled = dedicatedGatewayEnvironment()
            .withProperty("spring.flyway.enabled", "true")
            .withProperty("server.ssl.enabled", "true")
            .withProperty("server.ssl.client-auth", "need")
            .withProperty("server.ssl.bundle", "bim-worker-mtls");
        migrationsEnabled.setActiveProfiles(
            "production",
            "bim-worker-gateway"
        );

        assertThatThrownBy(
            () -> new BimWorkerRemoteGatewayTlsPreflight(migrationsEnabled)
                .afterPropertiesSet()
        ).hasMessageContaining("spring.flyway.enabled must be false");
    }

    @Test
    void productionRejectsWildcardOrLoopbackGatewayBinding() {
        for (String address : new String[] {
            "0.0.0.0", "::", "127.0.0.1", "localhost"
        }) {
            MockEnvironment environment = dedicatedGatewayEnvironment()
                .withProperty("server.address", address)
                .withProperty("server.ssl.enabled", "true")
                .withProperty("server.ssl.client-auth", "need")
                .withProperty("server.ssl.bundle", "bim-worker-mtls");
            environment.setActiveProfiles(
                "production",
                "bim-worker-gateway"
            );

            assertThatThrownBy(
                () -> new BimWorkerRemoteGatewayTlsPreflight(environment)
                    .afterPropertiesSet()
            ).hasMessageContaining("dedicated non-loopback address");
        }
    }

    @Test
    void localDevelopmentMayUseAnIsolatedNonTlsConnector() {
        MockEnvironment environment = new MockEnvironment();

        assertThatCode(
            () -> new BimWorkerRemoteGatewayTlsPreflight(environment)
                .afterPropertiesSet()
        ).doesNotThrowAnyException();
    }

    private static MockEnvironment dedicatedGatewayEnvironment() {
        return new MockEnvironment()
            .withProperty("server.address", "192.168.1.10")
            .withProperty("server.port", "18443")
            .withProperty("spring.flyway.enabled", "false")
            .withProperty("springdoc.api-docs.enabled", "false")
            .withProperty("delivery.asset.job-worker.enabled", "false")
            .withProperty(
                "delivery.storage.objectification.queue-worker.enabled",
                "false"
            )
            .withProperty("delivery.bim-lw.activation.worker", "false")
            .withProperty("delivery.bim-lw.activation.retry", "false")
            .withProperty("delivery.mobile.enabled", "false");
    }
}
