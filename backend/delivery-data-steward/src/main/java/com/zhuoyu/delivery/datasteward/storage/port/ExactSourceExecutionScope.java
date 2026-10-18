package com.zhuoyu.delivery.datasteward.storage.port;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable owned-attempt audience bound into an exact-source grant HMAC. */
public record ExactSourceExecutionScope(
    long attemptId,
    long jobId,
    long leaseEpoch,
    String fencingTokenDigest,
    String audience
) {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern AUDIENCE = Pattern.compile(
        "[a-z0-9][a-z0-9._:-]{0,127}"
    );

    public ExactSourceExecutionScope {
        if (attemptId <= 0L || jobId <= 0L || leaseEpoch <= 0L) {
            throw new IllegalArgumentException(
                "exact source execution ids must be positive"
            );
        }
        fencingTokenDigest = requireText(
            fencingTokenDigest,
            "fencingTokenDigest"
        ).toLowerCase(Locale.ROOT);
        if (!SHA256.matcher(fencingTokenDigest).matches()) {
            throw new IllegalArgumentException(
                "fencingTokenDigest must be SHA-256"
            );
        }
        audience = requireText(audience, "audience")
            .toLowerCase(Locale.ROOT);
        if (!AUDIENCE.matcher(audience).matches()) {
            throw new IllegalArgumentException("audience is invalid");
        }
    }

    @Override
    public String toString() {
        return "ExactSourceExecutionScope[<redacted>]";
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
