package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Typed, safe runtime failure returned by an IFC execution adapter. */
public final class BimLwV2IfcWorkerRuntimeException
    extends RuntimeException {

    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{1,96}");

    private final String code;
    private final Disposition disposition;

    public BimLwV2IfcWorkerRuntimeException(
        String code,
        String safeMessage,
        Disposition disposition,
        Throwable cause
    ) {
        super(requireText(safeMessage, "safeMessage"), cause);
        String normalizedCode = requireText(code, "code").toUpperCase(
            Locale.ROOT
        );
        if (!CODE.matcher(normalizedCode).matches()) {
            throw new IllegalArgumentException(
                "BIM-LW runtime failure code is invalid"
            );
        }
        this.code = normalizedCode;
        this.disposition = Objects.requireNonNull(
            disposition,
            "disposition"
        );
    }

    public String code() {
        return code;
    }

    public Disposition disposition() {
        return disposition;
    }

    public enum Disposition {
        RETRYABLE,
        FINAL,
        OWNERSHIP_LOST
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
