package com.zhuoyu.delivery.datasteward.storage;

final class StorageObjectIntegritySweepPolicy {

    Decision evaluate(
        StorageService.ObjectProbeResult probe,
        int consecutiveFailureCount,
        int requiredConfirmations
    ) {
        if (probe == null) {
            return Decision.SKIP;
        }
        if (probe.verified()) {
            return Decision.VERIFIED;
        }
        int confirmations = Math.max(2, requiredConfirmations);
        return consecutiveFailureCount >= confirmations
            ? Decision.MARK_REPAIR_REQUIRED
            : Decision.OBSERVE_AGAIN;
    }

    enum Decision {
        VERIFIED,
        OBSERVE_AGAIN,
        MARK_REPAIR_REQUIRED,
        SKIP
    }
}
