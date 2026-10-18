package com.zhuoyu.delivery.shared.contract.filedelivery;

public enum FileDeliveryCacheState {
    NOT_CACHED,
    QUEUED,
    UPLOADING,
    VERIFYING,
    READY,
    EVICTABLE,
    EVICTING,
    DELETED,
    FAILED
}
