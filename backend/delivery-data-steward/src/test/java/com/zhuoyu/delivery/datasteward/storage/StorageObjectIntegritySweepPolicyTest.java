package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StorageObjectIntegritySweepPolicyTest {

    private final StorageObjectIntegritySweepPolicy policy =
        new StorageObjectIntegritySweepPolicy();

    @Test
    void skipsWhenNoProbeResultIsAvailable() {
        assertThat(policy.evaluate(null, 0, 2))
            .isEqualTo(StorageObjectIntegritySweepPolicy.Decision.SKIP);
    }

    @Test
    void keepsVerifiedObjectsInTheReadableState() {
        StorageService.ObjectProbeResult verified = new StorageService.ObjectProbeResult(
            true, true, false, 128L, "etag", null);

        assertThat(policy.evaluate(verified, 0, 2))
            .isEqualTo(StorageObjectIntegritySweepPolicy.Decision.VERIFIED);
    }

    @Test
    void requiresTwoConsecutiveFailuresBeforeRepair() {
        StorageService.ObjectProbeResult missing = new StorageService.ObjectProbeResult(
            false, false, true, null, null, "OBJECT_MISSING");

        assertThat(policy.evaluate(missing, 1, 2))
            .isEqualTo(StorageObjectIntegritySweepPolicy.Decision.OBSERVE_AGAIN);
        assertThat(policy.evaluate(missing, 2, 2))
            .isEqualTo(StorageObjectIntegritySweepPolicy.Decision.MARK_REPAIR_REQUIRED);
    }

    @Test
    void neverAllowsConfigurationToDisableDoubleConfirmation() {
        StorageService.ObjectProbeResult mismatch = new StorageService.ObjectProbeResult(
            false, true, false, 127L, "etag", "SIZE_MISMATCH");

        assertThat(policy.evaluate(mismatch, 1, 1))
            .isEqualTo(StorageObjectIntegritySweepPolicy.Decision.OBSERVE_AGAIN);
        assertThat(policy.evaluate(mismatch, 2, 1))
            .isEqualTo(StorageObjectIntegritySweepPolicy.Decision.MARK_REPAIR_REQUIRED);
    }
}
