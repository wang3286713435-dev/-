package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Safe terminal result from one execution invocation. */
public final class BimLwV2AttemptExecutionException
    extends RuntimeException {

    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{1,96}");

    private final String code;
    private final Resolution resolution;

    BimLwV2AttemptExecutionException(
        String code,
        String safeMessage,
        Resolution resolution,
        RuntimeException cause
    ) {
        super(requireText(safeMessage, "safeMessage"), cause);
        String normalizedCode = requireText(code, "code").toUpperCase(
            Locale.ROOT
        );
        if (!CODE.matcher(normalizedCode).matches()) {
            throw new IllegalArgumentException(
                "BIM-LW execution failure code is invalid"
            );
        }
        this.code = normalizedCode;
        this.resolution = Objects.requireNonNull(
            resolution,
            "resolution"
        );
    }

    public String code() {
        return code;
    }

    public Resolution resolution() {
        return resolution;
    }

    public enum Resolution {
        OWNED_FAILURE,
        OUTCOME_UNKNOWN
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
