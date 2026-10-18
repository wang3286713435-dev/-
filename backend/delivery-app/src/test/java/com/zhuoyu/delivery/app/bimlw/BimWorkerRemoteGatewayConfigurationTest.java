package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationFragmentsProbeFactory;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.PortableDockerBimWorkerPublicationFragmentsProbeFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

class BimWorkerRemoteGatewayConfigurationTest {

    @Test
    void providesThePortableDigestPinnedFragmentsProbe() throws Exception {
        assertThat(
            BimWorkerRemoteGatewayConfiguration.class.getDeclaredMethod(
                "bimWorkerPublicationFragmentsProbeFactory",
                BimWorkerRemoteGatewayProperties.class
            ).getReturnType()
        ).isEqualTo(
            PortableDockerBimWorkerPublicationFragmentsProbeFactory.class
        );
    }

    @Test
    void entireObjectGraphIsAbsentUnlessExplicitlyEnabled() {
        ConditionalOnProperty gate = BimWorkerRemoteGatewayConfiguration.class
            .getAnnotation(ConditionalOnProperty.class);

        assertThat(gate.name()).containsExactly(
            "delivery.bim-lw.remote-gateway.enabled"
        );
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isFalse();
    }

    @Test
    void applicationConfigurationKeepsTheBrowserJvmGatewayFree()
        throws Exception {
        try (var input = getClass().getResourceAsStream("/application.yml")) {
            assertThat(input).isNotNull();
            String source = new String(
                input.readAllBytes(),
                StandardCharsets.UTF_8
            );
            assertThat(source)
                .contains(
                    "enabled: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_ENABLED:false}",
                    "token-hmac-key-base64: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_TOKEN_HMAC_KEY_BASE64:}",
                    "max-concurrent-ranges: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_MAX_CONCURRENT_RANGES:2}",
                    "max-concurrent-parts: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_MAX_CONCURRENT_PARTS:2}",
                    "fragments-probe-docker-executable: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_FRAGMENTS_PROBE_DOCKER_EXECUTABLE:}",
                    "fragments-probe-image: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_FRAGMENTS_PROBE_IMAGE:}",
                    "fragments-probe-timeout: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_FRAGMENTS_PROBE_TIMEOUT:PT10M}"
                )
                .doesNotContain(
                    "DELIVERY_BIM_LW_REMOTE_GATEWAY_ENABLED:true",
                    "DELIVERY_BIM_LW_REMOTE_GATEWAY_TLS_ENABLED",
                    "DELIVERY_BIM_LW_REMOTE_GATEWAY_TLS_KEY_STORE",
                    "DELIVERY_BIM_LW_REMOTE_GATEWAY_TLS_TRUST_STORE"
                );
        }
    }

    @Test
    void dedicatedProfileSeparatesTheGatewayFromTheBrowserAndSchedulers()
        throws Exception {
        try (var input = getClass().getResourceAsStream(
            "/application-bim-worker-gateway.yml"
        )) {
            assertThat(input).isNotNull();
            String source = new String(
                input.readAllBytes(),
                StandardCharsets.UTF_8
            );
            assertThat(source)
                .contains(
                    "address: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_BIND_ADDRESS:127.0.0.1}",
                    "port: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_PORT:18443}",
                    "enabled: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_TLS_ENABLED:true}",
                    "client-auth: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_TLS_CLIENT_AUTH:need}",
                    "key-store: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_TLS_KEY_STORE:}",
                    "trust-store: ${DELIVERY_BIM_LW_REMOTE_GATEWAY_TLS_TRUST_STORE:}",
                    "flyway:",
                    "api-docs:",
                    "job-worker:",
                    "queue-worker:",
                    "activation:",
                    "mobile:"
                )
                .doesNotContain("port: 8080", "address: 0.0.0.0");
        }
    }

    @Test
    void refusesToAssembleWithoutCanonicalSourceAuthorityAndFragmentsProbe()
        throws Exception {
        Set<Class<?>> sourceDependencies = Arrays.stream(
            BimWorkerRemoteGatewayConfiguration.class.getDeclaredMethod(
                "bimWorkerExactSource",
                ExactSourceGrantIssuer.class,
                ExactSourceGrantValidator.class,
                com.zhuoyu.delivery.datasteward.storage.port
                    .ObjectificationReadPort.class
            ).getParameterTypes()
        ).collect(Collectors.toSet());
        Set<Class<?>> publicationDependencies = Arrays.stream(
            BimWorkerRemoteGatewayConfiguration.class.getDeclaredMethods()
        )
            .filter(method -> method.getName().equals(
                "bimWorkerPublicationHandoff"
            ))
            .flatMap(method -> Arrays.stream(method.getParameterTypes()))
            .collect(Collectors.toSet());

        assertThat(sourceDependencies).contains(
            ExactSourceGrantIssuer.class,
            ExactSourceGrantValidator.class
        );
        assertThat(publicationDependencies).contains(
            BimWorkerPublicationFragmentsProbeFactory.class
        );
    }
}
