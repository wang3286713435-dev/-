package com.zhuoyu.delivery.datasteward.storage;

import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@Profile("!main-directory-v82-candidate")
public class StorageObjectificationAutopilotScanListener {

    private static final Logger log = LoggerFactory.getLogger(StorageObjectificationAutopilotScanListener.class);

    private final StorageMigrationApplicationService storageMigrationApplicationService;

    public StorageObjectificationAutopilotScanListener(
        StorageMigrationApplicationService storageMigrationApplicationService
    ) {
        this.storageMigrationApplicationService = storageMigrationApplicationService;
    }

    @EventListener
    public void onNasScanCompleted(NasScanCompletedEvent event) {
        try {
            storageMigrationApplicationService.handleNasScanCompleted(event);
        } catch (Exception exception) {
            log.warn("Objectification autopilot scan hook failed for taskId={}: {}",
                event.scanTaskId(), exception.getMessage());
        }
    }
}
