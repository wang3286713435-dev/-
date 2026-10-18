package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FileDeliveryQuotaPolicyTest {

    private static final long GIB = 1024L * 1024 * 1024;
    private final FileDeliveryQuotaPolicy policy = new FileDeliveryQuotaPolicy(
        200L * GIB,
        180L * GIB,
        160L * GIB
    );

    @Test
    void acceptsBelowTriggerRequestsCleanupAboveTriggerAndWaitsAboveHardLimit() {
        assertThat(policy.assess(100L * GIB, 10L * GIB))
            .isEqualTo(FileDeliveryQuotaPolicy.Decision.ACCEPT);
        assertThat(policy.assess(175L * GIB, 10L * GIB))
            .isEqualTo(FileDeliveryQuotaPolicy.Decision.ACCEPT_AND_CLEANUP);
        assertThat(policy.assess(195L * GIB, 10L * GIB))
            .isEqualTo(FileDeliveryQuotaPolicy.Decision.WAIT);
        assertThat(policy.cleanupTargetBytes()).isEqualTo(160L * GIB);
    }
}
