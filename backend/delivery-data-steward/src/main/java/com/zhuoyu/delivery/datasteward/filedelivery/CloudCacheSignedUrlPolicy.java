package com.zhuoyu.delivery.datasteward.filedelivery;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

final class CloudCacheSignedUrlPolicy {

    static final Duration MAX_TTL = Duration.ofMinutes(5);

    private final Clock clock;

    CloudCacheSignedUrlPolicy(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    Instant expiresAt(Duration timeToLive) {
        Duration safe = Objects.requireNonNull(timeToLive, "timeToLive");
        if (safe.isZero() || safe.isNegative() || safe.compareTo(MAX_TTL) > 0) {
            throw new IllegalArgumentException("signed URL TTL must not exceed five minutes");
        }
        return clock.instant().plus(safe);
    }
}
