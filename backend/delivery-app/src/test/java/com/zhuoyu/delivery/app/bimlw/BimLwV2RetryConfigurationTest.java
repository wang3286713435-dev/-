package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryCoordinator;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class BimLwV2RetryConfigurationTest {

    @Test
    void legacyRelaxedBindingEnvironmentCannotActivateRetry() {
        withSystemEnvironment(
            runner().withBean(
                BimLwV2RetryAdmissionPort.class,
                BimLwV2RetryConfigurationTest::admission
            ),
            Map.of(
                "DELIVERY_BIM_LW_WORKER_ENABLED", "true",
                "DELIVERY_BIM_LW_RETRY_ENABLED", "true"
            )
        ).run(context -> {
            assertThat(context).hasNotFailed();
            assertNoRetryPath(context);
            assertThat(context.getBeansOfType(BimLwV2RetryProperties.class))
                .isEmpty();
        });
    }

    @Test
    void enabledPropertyWithoutAuthoritativeAdmissionCreatesNoRetryPath() {
        runner()
            .withPropertyValues(
                "delivery.bim-lw.activation.worker=true",
                "delivery.bim-lw.activation.retry=true"
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertNoRetryPath(context);
            });
    }

    @Test
    void authoritativeAdmissionAndEnabledPropertyCreateTheRetryPath() {
        withSystemEnvironment(
            runner().withBean(
                BimLwV2RetryAdmissionPort.class,
                BimLwV2RetryConfigurationTest::admission
            ),
            Map.of(
                "DELIVERY_BIM_LW_ACTIVATION_WORKER", "true",
                "DELIVERY_BIM_LW_ACTIVATION_RETRY", "true"
            )
        ).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBeansOfType(BimLwV2RetryProperties.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(BimLwV2RetryScheduler.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(BimLwV2RetryCoordinator.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(BimLwV2RetryRequeuePort.class))
                    .hasSize(1);
        });
    }

    @Test
    void authoritativeAdmissionAndRetryEnabledWithoutWorkerCreateNoRetryPath() {
        runner()
            .withBean(
                BimLwV2RetryAdmissionPort.class,
                BimLwV2RetryConfigurationTest::admission
            )
            .withPropertyValues("delivery.bim-lw.activation.retry=true")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertNoRetryPath(context);
            });
    }

    @Test
    void authoritativeAdmissionWithDefaultPropertiesCreatesNoRetryPath() {
        runner()
            .withBean(
                BimLwV2RetryAdmissionPort.class,
                BimLwV2RetryConfigurationTest::admission
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertNoRetryPath(context);
            });
    }

    private static void assertNoRetryPath(
        org.springframework.context.ApplicationContext context
    ) {
        assertThat(context.getBeansOfType(BimLwV2RetryScheduler.class))
            .isEmpty();
        assertThat(context.getBeansOfType(BimLwV2RetryCoordinator.class))
            .isEmpty();
        assertThat(context.getBeansOfType(BimLwV2RetryRequeuePort.class))
            .isEmpty();
    }

    private static BimLwV2RetryAdmissionPort admission() {
        return (target, expectedFence) ->
            new BimLwV2RetryAdmissionPort.AdmissionSnapshot(
                BimLwV2RetryAdmissionPort.AdmissionDecision.ADMITTED,
                new BimLwV2RetryAdmissionPort.AdmissionFence(
                    1L,
                    1L,
                    0L,
                    0L,
                    2L,
                    0L
                )
            );
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
            .withBean(
                NamedParameterJdbcTemplate.class,
                () -> mock(NamedParameterJdbcTemplate.class)
            )
            .withBean(
                PlatformTransactionManager.class,
                () -> mock(PlatformTransactionManager.class)
            )
            .withUserConfiguration(BimLwV2RetryConfiguration.class);
    }

    private static ApplicationContextRunner withSystemEnvironment(
        ApplicationContextRunner runner,
        Map<String, Object> values
    ) {
        return runner.withInitializer(context ->
            context.getEnvironment().getPropertySources().addFirst(
                new SystemEnvironmentPropertySource(
                    "bim-lw-test-system-environment",
                    values
                )
            )
        );
    }
}
