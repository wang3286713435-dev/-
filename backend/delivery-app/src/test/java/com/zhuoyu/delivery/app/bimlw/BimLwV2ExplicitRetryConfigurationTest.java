package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryCoordinator;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class BimLwV2ExplicitRetryConfigurationTest {

    @Test
    void temporaryTargetsAreRejectedAtTheSharedRetryPortBeforeAnyRetryTransaction() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var manager = mock(PlatformTransactionManager.class);
        org.mockito.Mockito.when(jdbc.queryForObject(org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyMap(), org.mockito.ArgumentMatchers.eq(Integer.class))).thenReturn(1);
        var retry = new BimLwV2ExplicitRetryConfiguration().bimLwV2ExplicitRetryPort(jdbc, manager, admission());
        assertThat(retry.requeue(new BimLwV2ExplicitRetryPort.ExplicitRetryCommand(1,2,3,4,5,6,7,8,"a".repeat(64),9)))
            .isEqualTo(BimLwV2ExplicitRetryPort.ExplicitRetryResult.NOT_ADMITTED);
        org.mockito.Mockito.verifyNoInteractions(manager);
    }

    @Test
    void authoritativeAdmissionExposesOnlyTheUserInitiatedRetryPortByDefault() {
        runner()
            .withBean(
                BimLwV2RetryAdmissionPort.class,
                BimLwV2ExplicitRetryConfigurationTest::admission
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBeansOfType(BimLwV2ExplicitRetryPort.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(BimLwV2RetryRequeuePort.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(BimLwV2RetryCoordinator.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(BimLwV2RetryScheduler.class))
                    .isEmpty();
            });
    }

    @Test
    void noAdmissionMeansNoUserInitiatedRetryPort() {
        runner().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeansOfType(BimLwV2ExplicitRetryPort.class))
                .isEmpty();
        });
    }

    @Test
    void enablingTheLocalSchedulerDoesNotCreateASecondExplicitRetryPort() {
        new ApplicationContextRunner()
            .withBean(
                NamedParameterJdbcTemplate.class,
                () -> mock(NamedParameterJdbcTemplate.class)
            )
            .withBean(
                PlatformTransactionManager.class,
                () -> mock(PlatformTransactionManager.class)
            )
            .withBean(
                BimLwV2RetryAdmissionPort.class,
                BimLwV2ExplicitRetryConfigurationTest::admission
            )
            .withPropertyValues(
                "delivery.bim-lw.activation.worker=true",
                "delivery.bim-lw.activation.retry=true"
            )
            .withUserConfiguration(
                BimLwV2ExplicitRetryConfiguration.class,
                BimLwV2RetryConfiguration.class
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBeansOfType(BimLwV2ExplicitRetryPort.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(BimLwV2RetryRequeuePort.class))
                    .hasSize(1);
            });
    }

    private static BimLwV2RetryAdmissionPort admission() {
        return (target, expectedFence) ->
            new BimLwV2RetryAdmissionPort.AdmissionSnapshot(
                BimLwV2RetryAdmissionPort.AdmissionDecision.ADMITTED,
                new BimLwV2RetryAdmissionPort.AdmissionFence(
                    1L, 1L, 0L, 0L, 2L, 0L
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
            .withUserConfiguration(BimLwV2ExplicitRetryConfiguration.class);
    }
}
