package com.zhuoyu.delivery.visualization.bimlw.runtime;

/** Stable failure that never includes argv, paths, logs, model ids or secrets. */
public final class BimLwRestrictedContainerRuntimeException
    extends RuntimeException {

    private final String errorCode;

    public BimLwRestrictedContainerRuntimeException(String errorCode) {
        super(errorCode);
        if (errorCode == null || errorCode.isBlank()) {
            throw new IllegalArgumentException("errorCode must not be blank");
        }
        this.errorCode = errorCode;
    }

    public String errorCode() {
        return errorCode;
    }
}
