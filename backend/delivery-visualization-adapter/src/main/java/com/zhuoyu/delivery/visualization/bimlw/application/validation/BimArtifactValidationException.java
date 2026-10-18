package com.zhuoyu.delivery.visualization.bimlw.application.validation;

import java.util.regex.Pattern;

/**
 * Fail-closed exception for one semantic artifact-set validation attempt.
 *
 * <p>The message deliberately contains only the stable failure code. Payload
 * content, storage coordinates and lower-level exception messages are never
 * reflected to callers.</p>
 */
public final class BimArtifactValidationException extends RuntimeException {

    private static final Pattern SAFE_FAILURE_CODE = Pattern.compile(
        "[A-Z][A-Z0-9_]{2,127}"
    );

    private final String failureCode;

    public BimArtifactValidationException(String failureCode) {
        this(failureCode, null);
    }

    public BimArtifactValidationException(
        String failureCode,
        Throwable cause
    ) {
        super(failureCode, cause);
        if (
            failureCode == null
                || !SAFE_FAILURE_CODE.matcher(failureCode).matches()
        ) {
            throw new IllegalArgumentException("failureCode must be a safe stable code");
        }
        this.failureCode = failureCode;
    }

    public String failureCode() {
        return failureCode;
    }
}
