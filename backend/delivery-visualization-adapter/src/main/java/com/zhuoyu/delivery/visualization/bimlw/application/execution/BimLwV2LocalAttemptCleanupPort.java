package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Persists the obligation to remove one worker-local attempt directory.
 *
 * <p>The durable side stores only opaque hashes and attempt identifiers. The
 * raw marker nonce exists only in this in-memory registration and in the
 * private marker file inside the attempt directory.</p>
 */
public interface BimLwV2LocalAttemptCleanupPort {

    String MARKER_FILE_NAME = ".bim-lw-cleanup";

    Registration register(BimLwV2AttemptClaim claim);

    void complete(Registration registration);

    void defer(Registration registration, String failureCode);

    record Registration(
        long jobId,
        long attemptId,
        long leaseEpoch,
        String markerNonce
    ) {
        private static final Pattern NONCE = Pattern.compile("[a-f0-9]{64}");

        public Registration {
            if (jobId <= 0L || attemptId <= 0L || leaseEpoch <= 0L) {
                throw new IllegalArgumentException(
                    "local cleanup registration identifiers are invalid"
                );
            }
            markerNonce = Objects.requireNonNull(
                markerNonce,
                "markerNonce"
            ).trim().toLowerCase(Locale.ROOT);
            if (!NONCE.matcher(markerNonce).matches()) {
                throw new IllegalArgumentException(
                    "local cleanup marker nonce is invalid"
                );
            }
        }

        @Override
        public String toString() {
            return "Registration[jobId=" + jobId
                + ", attemptId=" + attemptId
                + ", leaseEpoch=" + leaseEpoch
                + ", markerNonce=<redacted>]";
        }
    }
}
