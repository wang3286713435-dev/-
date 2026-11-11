package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.datasteward.asset.application.ProjectAssetReadScope;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageHighConfidenceSourceGovernanceApplicationService;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class StorageObjectificationAutopilotSchedulerTest {

    @Test
    void existingTickRunsBoundedGovernanceStepsWithoutBlockingOnOneFailure() {
        StorageMigrationApplicationService migration =
            mock(StorageMigrationApplicationService.class);
        StorageObjectificationFailureReclassificationService reclassification =
            mock(StorageObjectificationFailureReclassificationService.class);
        StorageHighConfidenceSourceGovernanceApplicationService highConfidence =
            mock(StorageHighConfidenceSourceGovernanceApplicationService.class);
        StorageFileSourceGovernanceApplicationService fileSource =
            mock(StorageFileSourceGovernanceApplicationService.class);
        StorageObjectIntegritySweepService integritySweep =
            mock(StorageObjectIntegritySweepService.class);
        doThrow(new IllegalStateException("integrity fixture"))
            .when(integritySweep).runAutomaticBatch();
        doThrow(new IllegalStateException("migration fixture"))
            .when(migration).runScheduledObjectificationAutopilotTick();

        new StorageObjectificationAutopilotScheduler(
            migration, reclassification, highConfidence, fileSource, integritySweep).tick();

        InOrder order = inOrder(
            integritySweep, migration, reclassification, highConfidence, fileSource);
        order.verify(integritySweep).runAutomaticBatch();
        order.verify(reclassification).runAutomaticBatch();
        order.verify(highConfidence).enrichPendingChecksumBatch();
        order.verify(highConfidence).applyEligibleAutopilotBatch();
        order.verify(migration).runScheduledObjectificationAutopilotTick();
        order.verify(fileSource).refreshPendingProjectNotifications(10);
    }

    @Test
    void isolatedCandidateCanDisableTheAutopilotSchedulerBean() {
        contextRunner()
            .withPropertyValues("spring.task.scheduling.enabled=false")
            .run(context -> assertThat(
                context.getBeansOfType(StorageObjectificationAutopilotScheduler.class)).isEmpty());
    }

    @Test
    void productionDefaultKeepsTheAutopilotSchedulerEnabled() {
        contextRunner().run(context -> assertThat(
            context.getBeansOfType(StorageObjectificationAutopilotScheduler.class)).hasSize(1));
    }

    private ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner()
            .withBean(ProjectAssetReadScope.class, () -> mock(ProjectAssetReadScope.class))
            .withBean(StorageMigrationApplicationService.class,
                () -> mock(StorageMigrationApplicationService.class))
            .withBean(StorageObjectificationFailureReclassificationService.class,
                () -> mock(StorageObjectificationFailureReclassificationService.class))
            .withBean(StorageHighConfidenceSourceGovernanceApplicationService.class,
                () -> mock(StorageHighConfidenceSourceGovernanceApplicationService.class))
            .withBean(StorageFileSourceGovernanceApplicationService.class,
                () -> mock(StorageFileSourceGovernanceApplicationService.class))
            .withBean(StorageObjectIntegritySweepService.class,
                () -> mock(StorageObjectIntegritySweepService.class))
            .withUserConfiguration(StorageObjectificationAutopilotScheduler.class);
    }
}
