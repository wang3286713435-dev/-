package com.zhuoyu.delivery.datasteward.storage;

final class StorageObjectificationQueueCapacityPolicy {

    static final long MAX_FILE_SIZE_BYTES = 16L * 1024L * 1024L * 1024L;

    long maximumFileSizeBytes() {
        return MAX_FILE_SIZE_BYTES;
    }

    boolean supportsFile(long sizeBytes) {
        return sizeBytes >= 0L && sizeBytes <= maximumFileSizeBytes();
    }

    long maximumBytesPerProject(long configuredTotalBytes) {
        return Math.min(configuredTotalBytes, MAX_FILE_SIZE_BYTES);
    }

    BatchAdmission evaluateBatchAdmission(
        long candidateSizeBytes,
        long selectedFileCount,
        long selectedBytes,
        long ordinaryBatchBudgetBytes
    ) {
        if (!supportsFile(candidateSizeBytes)
            || selectedFileCount < 0L
            || selectedBytes < 0L
            || ordinaryBatchBudgetBytes <= 0L) {
            return BatchAdmission.rejected();
        }
        if (candidateSizeBytes > ordinaryBatchBudgetBytes) {
            return selectedFileCount == 0L && selectedBytes == 0L
                ? BatchAdmission.singletonAccepted()
                : BatchAdmission.rejected();
        }
        if (selectedBytes > ordinaryBatchBudgetBytes - candidateSizeBytes) {
            return BatchAdmission.rejected();
        }
        return BatchAdmission.batchAccepted();
    }

    record BatchAdmission(boolean accepted, boolean singleton) {

        private static BatchAdmission rejected() {
            return new BatchAdmission(false, false);
        }

        private static BatchAdmission singletonAccepted() {
            return new BatchAdmission(true, true);
        }

        private static BatchAdmission batchAccepted() {
            return new BatchAdmission(true, false);
        }
    }
}
