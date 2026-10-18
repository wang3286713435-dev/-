package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2CompletedPublicationRecoveryService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class BimLwV2PublicationRecoverySpringGraphTest {

    @Test
    void defaultDisabledDoesNotConstructAnyPublicationRecoveryBean() {
        assertRecoveryGraphAbsent(new ApplicationContextRunner());
    }

    @Test
    void explicitFalseDoesNotConstructAnyPublicationRecoveryBean() {
        assertRecoveryGraphAbsent(
            new ApplicationContextRunner().withPropertyValues(
                "delivery.bim-lw.activation.worker=false"
            )
        );
    }

    private static void assertRecoveryGraphAbsent(
        ApplicationContextRunner runner
    ) {
        runner
            .withUserConfiguration(BimLwV2WorkerConfiguration.class)
            .run(context -> {
                assertThat(
                    context.getBeansOfType(
                        BimLwV2CompletedPublicationRecoveryService.class
                    )
                ).isEmpty();
                assertThat(
                    context.getBeansOfType(
                        BimLwV2CompletedPublicationRecoveryLoop.class
                    )
                ).isEmpty();
                assertThat(
                    context.getBeansOfType(
                        BimLwV2CompletedPublicationRecoveryScheduler.class
                    )
                ).isEmpty();
                assertThat(
                    context.getBeansOfType(
                        BimLwV2PublicationRecoveryCandidates.class
                    )
                ).isEmpty();
                assertThat(
                    context.getBeansOfType(
                        BimLwV2RecoveryIdentityGenerator.class
                    )
                ).isEmpty();
            });
    }
}
