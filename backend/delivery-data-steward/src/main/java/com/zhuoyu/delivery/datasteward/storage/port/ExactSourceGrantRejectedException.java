package com.zhuoyu.delivery.datasteward.storage.port;

import java.util.Objects;

/** Safe, stable rejection raised before an exact object source is opened. */
public final class ExactSourceGrantRejectedException extends RuntimeException {

    private final String code;

    ExactSourceGrantRejectedException(String code, String safeMessage) {
        super(Objects.requireNonNull(safeMessage, "safeMessage"));
        this.code = Objects.requireNonNull(code, "code");
    }

    public String code() {
        return code;
    }
}
