package com.zhuoyu.delivery.datasteward.storage;

import io.minio.ObjectWriteArgs;

final class StorageObjectificationQueueCapacityPolicy {

    static final long MAX_FILE_SIZE_BYTES = ObjectWriteArgs.MAX_OBJECT_SIZE;

    long maximumFileSizeBytes() {
        return MAX_FILE_SIZE_BYTES;
    }

    boolean supportsFile(long sizeBytes) {
        return sizeBytes > 0L && sizeBytes <= maximumFileSizeBytes();
    }

    long maximumBytesPerProject(long configuredTotalBytes) {
        return Math.min(configuredTotalBytes, MAX_FILE_SIZE_BYTES);
    }
}
