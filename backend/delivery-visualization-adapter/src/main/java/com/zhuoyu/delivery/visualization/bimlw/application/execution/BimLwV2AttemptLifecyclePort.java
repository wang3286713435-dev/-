package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;

/** Narrow fenced lifecycle writes needed by one already-owned execution. */
public interface BimLwV2AttemptLifecyclePort {

    void renewLease(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        long leaseSeconds
    );

    void failOwnedAttempt(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        FailureDisposition disposition,
        String failureCode,
        String safeMessage
    );

    void markOutcomeUnknown(BimLwV2AttemptClaim claim);

    default void markRemoteOutcomeUnknown(BimLwV2AttemptClaim claim) { markOutcomeUnknown(claim); }

    enum FailureDisposition {
        RETRYABLE,
        FINAL
    }
}
