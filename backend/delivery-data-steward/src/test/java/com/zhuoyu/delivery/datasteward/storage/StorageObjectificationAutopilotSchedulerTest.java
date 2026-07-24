package com.zhuoyu.delivery.datasteward.storage;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageHighConfidenceSourceGovernanceApplicationService;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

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
        doThrow(new IllegalStateException("migration fixture"))
            .when(migration).runScheduledObjectificationAutopilotTick();

        new StorageObjectificationAutopilotScheduler(
            migration, reclassification, highConfidence, fileSource).tick();

        InOrder order = inOrder(migration, reclassification, highConfidence, fileSource);
        order.verify(migration).runScheduledObjectificationAutopilotTick();
        order.verify(reclassification).runAutomaticBatch();
        order.verify(highConfidence).enrichPendingChecksumBatch();
        order.verify(highConfidence).applyEligibleAutopilotBatch();
        order.verify(fileSource).refreshPendingProjectNotifications(10);
    }
}
