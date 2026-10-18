package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class BimLwV2ArtifactWriteRecoverySchedulerTest {

    private final ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withBean(StorageService.class, () -> mock(StorageService.class))
            .withUserConfiguration(
                BimLwV2ArtifactWriteRecoveryScheduler.class
            );

    @Test
    void workerDisabledLeavesArtifactWriteRecoveryUnscheduled() {
        contextRunner.run(context -> assertThat(
            context.getBeansOfType(
                BimLwV2ArtifactWriteRecoveryScheduler.class
            )
        ).isEmpty());

        contextRunner
            .withPropertyValues("delivery.bim-lw.activation.worker=false")
            .run(context -> assertThat(
                context.getBeansOfType(
                    BimLwV2ArtifactWriteRecoveryScheduler.class
                )
            ).isEmpty());
    }

    @Test
    void workerEnabledCreatesOneControlledRecoveryScheduler() {
        contextRunner
            .withPropertyValues("delivery.bim-lw.activation.worker=true")
            .run(context -> assertThat(
                context.getBeansOfType(
                    BimLwV2ArtifactWriteRecoveryScheduler.class
                )
            ).hasSize(1));
    }

    @Test
    void controlledSchedulerDelegatesToTheStorageRecoveryService() {
        StorageService storage = mock(StorageService.class);
        new BimLwV2ArtifactWriteRecoveryScheduler(storage).reconcile();

        verify(storage).reconcileStaleVerifiedBimArtifactWrites();
    }
}
