package com.zhuoyu.delivery.datasteward.filetask;

import java.lang.management.ManagementFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    prefix = "delivery.file-task",
    name = "worker-enabled",
    havingValue = "true",
    matchIfMissing = false
)
public class FileTaskWorkerScheduler {

    private static final int MAINTENANCE_LIMIT = 100;

    private final FileTaskWorkerBoundary worker;
    private final String leaseOwner;

    public FileTaskWorkerScheduler(FileTaskWorkerBoundary worker) {
        this.worker = worker;
        this.leaseOwner = "file-task:" + ManagementFactory.getRuntimeMXBean().getName();
    }

    @Scheduled(fixedDelayString = "${delivery.file-task.poll-delay-ms:1000}")
    public void tick() {
        worker.runMaintenance(MAINTENANCE_LIMIT);
        worker.runNextDirectoryCopy(leaseOwner);
        worker.runNextBatch(leaseOwner);
        worker.runNextZip(leaseOwner);
        worker.runNextOfficePreview(leaseOwner);
    }
}
