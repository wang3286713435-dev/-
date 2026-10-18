package com.zhuoyu.delivery.visualization.bimlw.platform.fragments;

/** Fail-closed probe error containing no process log or storage coordinate. */
public final class BimFragmentsProbeException extends RuntimeException {

    private final String errorCode;

    public BimFragmentsProbeException(String errorCode) {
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
