package com.zhuoyu.delivery.datasteward.storage;

import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageHighConfidenceSourceGovernanceApplicationService;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class StorageObjectificationAutopilotScheduler {

    private static final Logger log = LoggerFactory.getLogger(StorageObjectificationAutopilotScheduler.class);

    private final StorageMigrationApplicationService storageMigrationApplicationService;
    private final StorageObjectificationFailureReclassificationService
        failureReclassificationService;
    private final StorageHighConfidenceSourceGovernanceApplicationService
        highConfidenceGovernanceService;
    private final StorageFileSourceGovernanceApplicationService
        fileSourceGovernanceService;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public StorageObjectificationAutopilotScheduler(
        StorageMigrationApplicationService storageMigrationApplicationService,
        StorageObjectificationFailureReclassificationService
            failureReclassificationService,
        StorageHighConfidenceSourceGovernanceApplicationService
            highConfidenceGovernanceService,
        StorageFileSourceGovernanceApplicationService fileSourceGovernanceService
    ) {
        this.storageMigrationApplicationService = storageMigrationApplicationService;
        this.failureReclassificationService = failureReclassificationService;
        this.highConfidenceGovernanceService = highConfidenceGovernanceService;
        this.fileSourceGovernanceService = fileSourceGovernanceService;
    }

    @Scheduled(
        initialDelayString = "${delivery.storage.objectification.autopilot.initial-delay-ms:30000}",
        fixedDelayString = "${delivery.storage.objectification.autopilot.interval-ms:60000}"
    )
    public void tick() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            runMigrationTick();
            runFailureReclassification();
            runChecksumEnrichment();
            runEligibleGovernance();
            refreshGovernanceNotifications();
        } finally {
            running.set(false);
        }
    }

    private void runMigrationTick() {
        try {
            storageMigrationApplicationService.runScheduledObjectificationAutopilotTick();
        } catch (Exception exception) {
            log.warn("Storage objectification autopilot heartbeat failed safely ({})",
                exception.getClass().getSimpleName());
        }
    }

    private void runFailureReclassification() {
        try {
            failureReclassificationService.runAutomaticBatch();
        } catch (Exception exception) {
            log.warn("Failure-pool auto-convergence skipped safely ({})",
                exception.getClass().getSimpleName());
        }
    }

    private void runChecksumEnrichment() {
        try {
            highConfidenceGovernanceService.enrichPendingChecksumBatch();
        } catch (Exception exception) {
            log.warn("Source-governance checksum batch skipped safely ({})",
                exception.getClass().getSimpleName());
        }
    }

    private void runEligibleGovernance() {
        try {
            highConfidenceGovernanceService.applyEligibleAutopilotBatch();
        } catch (Exception exception) {
            log.warn("Eligible source-governance batch skipped safely ({})",
                exception.getClass().getSimpleName());
        }
    }

    private void refreshGovernanceNotifications() {
        try {
            fileSourceGovernanceService.refreshPendingProjectNotifications(10);
        } catch (Exception exception) {
            log.warn("Source-governance notification refresh skipped safely ({})",
                exception.getClass().getSimpleName());
        }
    }
}
