package com.zhuoyu.delivery.datasteward.filedelivery;

final class FileDeliveryDownloadRoutingPolicy {

    private final long cacheThresholdBytes;

    FileDeliveryDownloadRoutingPolicy(long cacheThresholdBytes) {
        this.cacheThresholdBytes = cacheThresholdBytes;
    }

    Mode decide(long sizeBytes, boolean readyCache) {
        if (sizeBytes <= cacheThresholdBytes) {
            return Mode.DIRECT;
        }
        return readyCache ? Mode.CACHE_READY : Mode.DIRECT_AND_WARMING;
    }

    enum Mode {
        DIRECT,
        DIRECT_AND_WARMING,
        CACHE_READY
    }
}
