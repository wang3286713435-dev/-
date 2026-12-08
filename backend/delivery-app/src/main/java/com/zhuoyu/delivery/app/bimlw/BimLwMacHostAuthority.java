package com.zhuoyu.delivery.app.bimlw;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Supplier;

/** Admission for a private Mac trial, not a system-wide worker or a developer override. */
final class BimLwMacHostAuthority {

    private static final Duration MIN_OBSERVATION = Duration.ofSeconds(120);
    private static final Duration MAX_AGE = Duration.ofSeconds(5);
    private final Clock clock;
    private final Identity expected;
    private final Supplier<Identity> readLiveIdentity;
    private final Supplier<Observation> readObservation;

    BimLwMacHostAuthority(Clock clock, Identity expected, Supplier<Identity> readLiveIdentity,
        Supplier<Observation> readObservation) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.expected = Objects.requireNonNull(expected, "expected");
        this.readLiveIdentity = Objects.requireNonNull(readLiveIdentity, "readLiveIdentity");
        this.readObservation = Objects.requireNonNull(readObservation, "readObservation");
    }

    void requireAdmission() {
        requireSameHost();
        Instant now = clock.instant();
        Observation sample = readObservation.get();
        if (sample == null || !expected.equals(sample.identity()) || !sample.eligible()
            || sample.observedAt().isAfter(now)
            || Duration.between(sample.observedAt(), now).compareTo(MAX_AGE) > 0
            || sample.quietSince().isAfter(sample.observedAt())) {
            throw new IllegalStateException("BIM-LW Mac host admission not proven");
        }
        if (Duration.between(sample.quietSince(), sample.observedAt()).compareTo(MIN_OBSERVATION) < 0) {
            throw new WarmingUp();
        }
    }

    static final class WarmingUp extends IllegalStateException {
        WarmingUp() {
            super("BIM-LW Mac worker is collecting healthy observations");
        }
    }

    void requireSameHost() {
        if (!expected.equals(readLiveIdentity.get())) {
            throw new IllegalStateException("BIM-LW Mac host identity changed");
        }
    }

    record Identity(String bootSessionId, long backendPid, String backendJarSha256, String runnerSha256) {
        Identity {
            if (bootSessionId == null || !bootSessionId.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                || backendPid <= 1
                || !isSha256(backendJarSha256) || !isSha256(runnerSha256)) {
                throw new IllegalArgumentException("BIM-LW Mac host identity is invalid");
            }
        }

        private static boolean isSha256(String value) {
            return value != null && value.matches("[0-9a-f]{64}");
        }
    }

    record Observation(Identity identity, Instant quietSince, Instant observedAt, boolean eligible) {
        Observation {
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(quietSince, "quietSince");
            Objects.requireNonNull(observedAt, "observedAt");
        }
    }
}
