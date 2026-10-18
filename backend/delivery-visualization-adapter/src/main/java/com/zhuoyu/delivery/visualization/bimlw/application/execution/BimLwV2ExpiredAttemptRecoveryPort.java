package com.zhuoyu.delivery.visualization.bimlw.application.execution;

/** Fences expired pre-publication attempts before new pending work is claimed. */
@FunctionalInterface
public interface BimLwV2ExpiredAttemptRecoveryPort {

    int recoverExpiredAttempts(int maxAttempts);

    static BimLwV2ExpiredAttemptRecoveryPort disabled() {
        return maxAttempts -> 0;
    }
}
