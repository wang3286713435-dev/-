package com.zhuoyu.delivery.datasteward.filedelivery;

final class FileDeliveryQuotaPolicy {

    enum Decision {
        ACCEPT,
        ACCEPT_AND_CLEANUP,
        WAIT
    }

    private final long hardLimitBytes;
    private final long cleanupTriggerBytes;
    private final long cleanupTargetBytes;

    FileDeliveryQuotaPolicy(
        long hardLimitBytes,
        long cleanupTriggerBytes,
        long cleanupTargetBytes
    ) {
        if (cleanupTargetBytes <= 0L
            || cleanupTargetBytes > cleanupTriggerBytes
            || cleanupTriggerBytes > hardLimitBytes) {
            throw new IllegalArgumentException("invalid file delivery quota");
        }
        this.hardLimitBytes = hardLimitBytes;
        this.cleanupTriggerBytes = cleanupTriggerBytes;
        this.cleanupTargetBytes = cleanupTargetBytes;
    }

    Decision assess(long committedBytes, long requestedBytes) {
        if (committedBytes < 0L || requestedBytes <= 0L
            || committedBytes > Long.MAX_VALUE - requestedBytes) {
            throw new IllegalArgumentException("invalid quota usage");
        }
        long projected = committedBytes + requestedBytes;
        if (projected > hardLimitBytes) {
            return Decision.WAIT;
        }
        return projected >= cleanupTriggerBytes
            ? Decision.ACCEPT_AND_CLEANUP
            : Decision.ACCEPT;
    }

    long hardLimitBytes() {
        return hardLimitBytes;
    }

    long cleanupTriggerBytes() {
        return cleanupTriggerBytes;
    }

    long cleanupTargetBytes() {
        return cleanupTargetBytes;
    }
}
