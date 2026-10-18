package com.zhuoyu.delivery.shared.contract.filedelivery;

public enum FileDeliveryShareState {
    PENDING_CACHE,
    PREPARATION_FAILED,
    ACTIVE,
    REVOKED,
    EXPIRED,
    EXHAUSTED,
    SOURCE_INVALID
}
