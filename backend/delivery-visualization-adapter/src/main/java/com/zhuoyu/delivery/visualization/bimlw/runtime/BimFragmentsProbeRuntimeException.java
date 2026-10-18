package com.zhuoyu.delivery.visualization.bimlw.runtime;

/** Stable runtime error without command, path, environment or process output. */
public final class BimFragmentsProbeRuntimeException extends RuntimeException {

    private final String errorCode;

    public BimFragmentsProbeRuntimeException(String errorCode) {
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
