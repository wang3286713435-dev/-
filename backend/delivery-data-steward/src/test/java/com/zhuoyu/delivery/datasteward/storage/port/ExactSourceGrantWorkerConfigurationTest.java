package com.zhuoyu.delivery.datasteward.storage.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class ExactSourceGrantWorkerConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(ExactSourceGrantWorkerConfiguration.class)
        .withBean(
            NamedParameterJdbcTemplate.class,
            () -> mock(NamedParameterJdbcTemplate.class)
        )
        .withBean(
            PlatformTransactionManager.class,
            () -> mock(PlatformTransactionManager.class)
        );

    @Test
    void remoteGatewayCreatesCanonicalAuthorityWithoutStartingLocalWorker() {
        runner.withPropertyValues(
            "delivery.bim-lw.activation.worker=false",
            "delivery.bim-lw.remote-gateway.enabled=true"
        ).run(context -> {
            assertThat(context).hasSingleBean(ExactSourceGrantIssuer.class);
            assertThat(context).hasSingleBean(ExactSourceGrantValidator.class);
            assertThat(context.getBean(ExactSourceGrantIssuer.class))
                .isSameAs(context.getBean(ExactSourceGrantValidator.class));
        });
    }

    @Test
    void fileDeliveryWorkerRetainsCanonicalAuthorityWhenBimWorkersAreDisabled() {
        runner.withPropertyValues(
            "delivery.bim-lw.activation.worker=false",
            "delivery.bim-lw.remote-gateway.enabled=false",
            "delivery.file-delivery.worker-enabled=true"
        ).run(context -> {
            assertThat(context).hasSingleBean(ExactSourceGrantIssuer.class);
            assertThat(context).hasSingleBean(ExactSourceGrantValidator.class);
        });
    }

    @Test
    void autoDiscoveryCreatesCanonicalAuthorityWithoutStartingAnyWorker() {
        runner.withPropertyValues(
            "delivery.bim-lw.activation.worker=false",
            "delivery.bim-lw.remote-gateway.enabled=false",
            "delivery.file-delivery.worker-enabled=false",
            "delivery.bim-lw.automation.discovery-enabled=true"
        ).run(context -> {
            assertThat(context).hasSingleBean(ExactSourceGrantIssuer.class);
            assertThat(context).hasSingleBean(ExactSourceGrantValidator.class);
        });
    }

    @Test
    void macWorkerCanReadItsClaimedVersionWithOtherWorkersOff() {
        runner.withPropertyValues("delivery.bim-lw.mac-worker.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(ExactSourceGrantIssuer.class);
            assertThat(context.getBean(ExactSourceGrantIssuer.class))
                .isSameAs(context.getBean(ExactSourceGrantValidator.class));
        });
    }

    @Test
    void bothExecutionModesDisabledCreateNoGrantAuthority() {
        runner.withPropertyValues(
            "delivery.bim-lw.activation.worker=false",
            "delivery.bim-lw.remote-gateway.enabled=false"
        ).run(context -> {
            assertThat(context).doesNotHaveBean(ExactSourceGrantIssuer.class);
            assertThat(context).doesNotHaveBean(ExactSourceGrantValidator.class);
        });
    }
}
