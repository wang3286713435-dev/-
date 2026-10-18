package com.zhuoyu.delivery.shared.contract.file;

/** Stable, client-safe explanation of a file's current delivery availability. */
public enum FileAvailabilityReason {
    AVAILABLE,
    SOURCE_MISSING_CONFIRMED,
    NOT_OBJECTIFIED,
    PROCESSING,
    RECYCLED,
    ACCESS_REVOKED,
    UNSUPPORTED_PREVIEW
}
