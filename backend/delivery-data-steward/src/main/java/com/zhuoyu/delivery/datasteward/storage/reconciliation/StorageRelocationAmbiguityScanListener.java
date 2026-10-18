package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;

@Component
@Profile("!main-directory-v82-candidate")
public class StorageRelocationAmbiguityScanListener {

    private static final Logger log = LoggerFactory.getLogger(StorageRelocationAmbiguityScanListener.class);

    private final StorageRelocationAmbiguityApplicationService applicationService;
    private final StorageHighConfidenceSourceGovernanceApplicationService
        highConfidenceGovernanceService;
    private final StorageFileSourceGovernanceApplicationService
        fileSourceGovernanceService;
    private final TaskExecutor taskExecutor;

    public StorageRelocationAmbiguityScanListener(
        StorageRelocationAmbiguityApplicationService applicationService,
        StorageHighConfidenceSourceGovernanceApplicationService
            highConfidenceGovernanceService,
        StorageFileSourceGovernanceApplicationService fileSourceGovernanceService,
        @Qualifier("storageRelocationTaskExecutor") TaskExecutor taskExecutor
    ) {
        this.applicationService = applicationService;
        this.highConfidenceGovernanceService = highConfidenceGovernanceService;
        this.fileSourceGovernanceService = fileSourceGovernanceService;
        this.taskExecutor = taskExecutor;
    }

    @EventListener
    public void onNasScanCompleted(NasScanCompletedEvent event) {
        try {
            taskExecutor.execute(() -> handleCompletedScan(event));
        } catch (TaskRejectedException exception) {
            log.warn("Relocation ambiguity scan hook queue is full for taskId={}",
                event == null ? null : event.scanTaskId());
        }
    }

    private void handleCompletedScan(NasScanCompletedEvent event) {
        try {
            applicationService.handleCompletedScan(event);
        } catch (Exception exception) {
            log.warn("Relocation ambiguity scan hook failed for taskId={}: {}",
                event == null ? null : event.scanTaskId(), exception.getMessage());
        }
        try {
            highConfidenceGovernanceService.recordCompletedScanEvidence(event);
            highConfidenceGovernanceService.applyCompletedScanHighConfidence(event);
        } catch (Exception exception) {
            log.warn("High-confidence source governance scan hook failed for taskId={}: {}",
                event == null ? null : event.scanTaskId(), exception.getMessage());
        }
        try {
            fileSourceGovernanceService.refreshProjects(
                event == null ? null : event.projectIds());
        } catch (Exception exception) {
            log.warn("Source governance notification hook failed for taskId={}: {}",
                event == null ? null : event.scanTaskId(), exception.getMessage());
        }
    }
}
