package com.zhuoyu.delivery.datasteward.storage;

import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class StorageObjectificationAutopilotScheduler {

    private static final Logger log = LoggerFactory.getLogger(StorageObjectificationAutopilotScheduler.class);

    private final StorageMigrationApplicationService storageMigrationApplicationService;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public StorageObjectificationAutopilotScheduler(
        StorageMigrationApplicationService storageMigrationApplicationService
    ) {
        this.storageMigrationApplicationService = storageMigrationApplicationService;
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
            storageMigrationApplicationService.runScheduledObjectificationAutopilotTick();
        } catch (Exception exception) {
            log.warn(
                "Storage objectification autopilot heartbeat failed safely ({})",
                exception.getClass().getSimpleName()
            );
        } finally {
            running.set(false);
        }
    }
}
