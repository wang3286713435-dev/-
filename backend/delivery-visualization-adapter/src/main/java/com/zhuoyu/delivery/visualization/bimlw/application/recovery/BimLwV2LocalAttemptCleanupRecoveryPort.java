package com.zhuoyu.delivery.visualization.bimlw.application.recovery;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Durable, fenced recovery view of worker-local cleanup obligations. */
public interface BimLwV2LocalAttemptCleanupRecoveryPort {

    List<ClaimedCleanup> claimReady(int limit, long cleanupLeaseSeconds);

    void complete(ClaimedCleanup cleanup);

    void retry(ClaimedCleanup cleanup, String failureCode);

    void block(ClaimedCleanup cleanup, String failureCode);

    record ClaimedCleanup(
        long jobId,
        long attemptId,
        long leaseEpoch,
        long claimEpoch,
        String markerNonceHash
    ) {
        private static final Pattern SHA_256 = Pattern.compile("[a-f0-9]{64}");

        public ClaimedCleanup {
            if (
                jobId <= 0L
                    || attemptId <= 0L
                    || leaseEpoch <= 0L
                    || claimEpoch <= 0L
            ) {
                throw new IllegalArgumentException(
                    "local cleanup claim identifiers are invalid"
                );
            }
            markerNonceHash = Objects.requireNonNull(
                markerNonceHash,
                "markerNonceHash"
            ).trim().toLowerCase(Locale.ROOT);
            if (!SHA_256.matcher(markerNonceHash).matches()) {
                throw new IllegalArgumentException(
                    "local cleanup marker hash is invalid"
                );
            }
        }

        @Override
        public String toString() {
            return "ClaimedCleanup[jobId=" + jobId
                + ", attemptId=" + attemptId
                + ", leaseEpoch=" + leaseEpoch
                + ", claimEpoch=" + claimEpoch
                + ", markerNonceHash=<redacted>]";
        }
    }
}
