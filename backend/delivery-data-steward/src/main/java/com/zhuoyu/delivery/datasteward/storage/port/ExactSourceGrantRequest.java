package com.zhuoyu.delivery.datasteward.storage.port;

import java.util.Objects;

/** Complete immutable business and owned-attempt identity for one grant. */
public record ExactSourceGrantRequest(
    ExactSourceBinding binding,
    ExactSourceExecutionScope executionScope
) {

    public ExactSourceGrantRequest {
        binding = Objects.requireNonNull(binding, "binding");
        executionScope = Objects.requireNonNull(
            executionScope,
            "executionScope"
        );
    }

    @Override
    public String toString() {
        return "ExactSourceGrantRequest[<redacted>]";
    }
}
