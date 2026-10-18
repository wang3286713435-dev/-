package com.zhuoyu.delivery.shared.contract.filedelivery;

public enum FileDeliveryPreparationState {
    NOT_CACHED,
    QUEUED,
    UPLOADING,
    VERIFYING,
    READY,
    QUOTA_WAITING,
    FAILED,
    CANCELLED
}
