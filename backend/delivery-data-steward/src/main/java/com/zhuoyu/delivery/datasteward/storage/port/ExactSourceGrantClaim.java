package com.zhuoyu.delivery.datasteward.storage.port;

import java.util.Objects;

/** Minimal owned-attempt claim; callers cannot choose a source binding. */
public record ExactSourceGrantClaim(
    long attemptId,
    long jobId,
    long leaseEpoch,
    String fencingToken,
    ExactSourceGrantPurpose purpose
) {

    public ExactSourceGrantClaim(
        long attemptId,
        long jobId,
        long leaseEpoch,
        String fencingToken
    ) {
        this(attemptId, jobId, leaseEpoch, fencingToken, ExactSourceGrantPurpose.BIM_LW);
    }

    public ExactSourceGrantClaim {
        if (attemptId <= 0L || jobId <= 0L || leaseEpoch <= 0L) {
            throw new IllegalArgumentException(
                "exact source grant claim ids must be positive"
            );
        }
        fencingToken = requireText(fencingToken, "fencingToken");
        if (!fencingToken.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException(
                "fencingToken must be an opaque SHA-256 token"
            );
        }
        purpose = Objects.requireNonNull(purpose, "purpose");
    }

    @Override
    public String toString() {
        return "ExactSourceGrantClaim[attemptId=" + attemptId
            + ", jobId=" + jobId
            + ", leaseEpoch=" + leaseEpoch
            + ", purpose=" + purpose
            + ", fencingToken=<redacted>]";
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty() || safe.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(name + " is invalid");
        }
        return safe;
    }
}
