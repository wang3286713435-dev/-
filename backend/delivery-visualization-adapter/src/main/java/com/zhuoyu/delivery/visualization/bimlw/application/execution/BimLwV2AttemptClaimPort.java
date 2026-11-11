package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** Claims a bounded set of new, target-compatible BIM-LW V2 attempts. */
public interface BimLwV2AttemptClaimPort {

    int MAX_BATCH_SIZE = 100;

    List<ClaimedAttempt> claimPending(ClaimRequest request);

    record ClaimRequest(
        int maxJobs,
        String providerId,
        String workerBuildId,
        String converterVersion,
        String providerVersion,
        String configDigest,
        String leaseOwnerPrefix,
        int leaseSeconds,
        String authenticatedNodeHandle
    ) {

        public ClaimRequest(int maxJobs, String providerId, String workerBuildId,
            String converterVersion, String providerVersion, String configDigest,
            String leaseOwnerPrefix, int leaseSeconds) {
            this(maxJobs, providerId, workerBuildId, converterVersion, providerVersion,
                configDigest, leaseOwnerPrefix, leaseSeconds, null);
        }

        private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
        private static final Pattern OWNER_PREFIX = Pattern.compile(
            "[A-Za-z0-9._-]{1,95}"
        );

        public ClaimRequest {
            if (authenticatedNodeHandle != null
                && !authenticatedNodeHandle.matches("bimnode_[0-9a-f]{64}")) {
                throw new IllegalArgumentException("BIM-LW authenticated node identity is invalid");
            }
            if (maxJobs < 1 || maxJobs > MAX_BATCH_SIZE) {
                throw new IllegalArgumentException("BIM-LW claim batch is invalid");
            }
            providerId = requiredText(providerId, 64, "providerId");
            if (!"IFC_OPEN_SOURCE".equals(providerId)) {
                throw new IllegalArgumentException(
                    "BIM-LW provider is unsupported"
                );
            }
            workerBuildId = requiredText(workerBuildId, 128, "workerBuildId");
            converterVersion = requiredText(
                converterVersion,
                128,
                "converterVersion"
            );
            providerVersion = requiredText(providerVersion, 128, "providerVersion");
            if (configDigest == null || !SHA_256.matcher(configDigest).matches()) {
                throw new IllegalArgumentException(
                    "BIM-LW configDigest must be lowercase SHA-256"
                );
            }
            leaseOwnerPrefix = leaseOwnerPrefix == null
                ? ""
                : leaseOwnerPrefix.trim();
            if (!OWNER_PREFIX.matcher(leaseOwnerPrefix).matches()) {
                throw new IllegalArgumentException(
                    "BIM-LW leaseOwnerPrefix is invalid"
                );
            }
            if (leaseSeconds < 1 || leaseSeconds > 3600) {
                throw new IllegalArgumentException(
                    "BIM-LW lease duration is invalid"
                );
            }
        }
    }

    record ClaimedAttempt(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        int leaseSeconds,
        boolean joinedCallerTransaction
    ) {
        public ClaimedAttempt(BimLwV2AttemptClaim claim, String leaseOwner, int leaseSeconds) {
            this(claim, leaseOwner, leaseSeconds, false);
        }

        public ClaimedAttempt {
            claim = Objects.requireNonNull(claim, "claim");
            leaseOwner = requiredText(leaseOwner, 128, "leaseOwner");
            if (leaseSeconds < 1 || leaseSeconds > 3600) {
                throw new IllegalArgumentException(
                    "BIM-LW lease duration is invalid"
                );
            }
        }

        @Override
        public String toString() {
            return "ClaimedAttempt[claim=" + claim
                + ", leaseOwner=<redacted>, leaseSeconds=" + leaseSeconds + "]";
        }
    }

    private static String requiredText(String value, int maxLength, String name) {
        String safe = value == null ? "" : value.trim();
        if (safe.isEmpty() || safe.length() > maxLength) {
            throw new IllegalArgumentException("BIM-LW " + name + " is invalid");
        }
        return safe;
    }
}
