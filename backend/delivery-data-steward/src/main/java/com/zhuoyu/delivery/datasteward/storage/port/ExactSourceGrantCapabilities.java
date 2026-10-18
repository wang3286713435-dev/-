package com.zhuoyu.delivery.datasteward.storage.port;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

/** Package-private test primitive; production issuance is database-canonical. */
final class ExactSourceGrantCapabilities {

    private static final SecureRandom RANDOM = new SecureRandom();

    private ExactSourceGrantCapabilities() {
    }

    static Pair create(Duration timeToLive) {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                secret,
                Clock.systemUTC(),
                Objects.requireNonNull(timeToLive, "timeToLive")
            );
        return new Pair(authority, authority);
    }

    record Pair(
        InProcessExactSourceGrantAuthority issuer,
        ExactSourceGrantValidator validator
    ) {

        Pair {
            issuer = Objects.requireNonNull(issuer, "issuer");
            validator = Objects.requireNonNull(validator, "validator");
        }

        @Override
        public String toString() {
            return "ExactSourceGrantCapabilities.Pair[<redacted>]";
        }
    }

}
