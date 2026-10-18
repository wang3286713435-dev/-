package com.zhuoyu.delivery.datasteward.filedelivery;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    prefix = "delivery.file-delivery",
    name = "worker-enabled",
    havingValue = "true",
    matchIfMissing = false
)
class FileDeliveryQuotaCleanupScheduler {

    private final FileDeliveryQuotaService quota;

    FileDeliveryQuotaCleanupScheduler(FileDeliveryQuotaService quota) {
        this.quota = quota;
    }

    @Scheduled(fixedDelayString = "${delivery.file-delivery.cleanup-delay-ms:300000}")
    void cleanup() {
        quota.cleanupIfRequired();
    }
}
