package com.zhuoyu.delivery.visualization.bimlw.domain;

import java.util.Objects;

public record BimAttemptIdentity(
    BimJobIdentity jobIdentity,
    int attemptNumber,
    BimProviderId providerId
) {

    public BimAttemptIdentity {
        jobIdentity = Objects.requireNonNull(jobIdentity, "jobIdentity");
        if (attemptNumber <= 0) {
            throw new IllegalArgumentException("attemptNumber must be positive");
        }
        providerId = Objects.requireNonNull(providerId, "providerId");
    }
}
