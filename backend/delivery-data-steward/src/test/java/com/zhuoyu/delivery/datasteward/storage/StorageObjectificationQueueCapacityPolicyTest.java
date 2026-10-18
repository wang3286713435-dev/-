package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StorageObjectificationQueueCapacityPolicyTest {

    @Test
    void acceptsFilesAboveTwoGibibytesWithinSixteenGibibyteSafetyLimit() {
        StorageObjectificationQueueCapacityPolicy policy =
            new StorageObjectificationQueueCapacityPolicy();

        assertThat(policy.supportsFile(0L)).isTrue();
        assertThat(policy.supportsFile(2L * 1024L * 1024L * 1024L + 1L)).isTrue();
        assertThat(policy.supportsFile(14L * 1024L * 1024L * 1024L)).isTrue();
        assertThat(policy.maximumFileSizeBytes()).isEqualTo(16L * 1024L * 1024L * 1024L);
        assertThat(policy.supportsFile(16L * 1024L * 1024L * 1024L + 1L)).isFalse();
    }

    @Test
    void keepsProjectCapacityLargeEnoughForTheConfiguredQueueObject() {
        StorageObjectificationQueueCapacityPolicy policy =
            new StorageObjectificationQueueCapacityPolicy();

        assertThat(policy.maximumBytesPerProject(4L * 1024L * 1024L * 1024L))
            .isEqualTo(4L * 1024L * 1024L * 1024L);
    }

    @Test
    void admitsFileAboveOrdinaryBatchBudgetAsSingleton() {
        StorageObjectificationQueueCapacityPolicy policy =
            new StorageObjectificationQueueCapacityPolicy();

        StorageObjectificationQueueCapacityPolicy.BatchAdmission admission =
            policy.evaluateBatchAdmission(
                14L * 1024L * 1024L * 1024L,
                0,
                0L,
                4L * 1024L * 1024L * 1024L
            );

        assertThat(admission.accepted()).isTrue();
        assertThat(admission.singleton()).isTrue();
    }
}
