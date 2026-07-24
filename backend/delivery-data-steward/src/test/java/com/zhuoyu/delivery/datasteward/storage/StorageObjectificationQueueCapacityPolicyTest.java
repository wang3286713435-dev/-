package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import io.minio.ObjectWriteArgs;
import org.junit.jupiter.api.Test;

class StorageObjectificationQueueCapacityPolicyTest {

    @Test
    void acceptsFilesAboveTwoGibibytesWithinSdkObjectLimit() {
        StorageObjectificationQueueCapacityPolicy policy =
            new StorageObjectificationQueueCapacityPolicy();

        assertThat(policy.supportsFile(2L * 1024L * 1024L * 1024L + 1L)).isTrue();
        assertThat(policy.maximumFileSizeBytes()).isEqualTo(ObjectWriteArgs.MAX_OBJECT_SIZE);
        assertThat(policy.supportsFile(ObjectWriteArgs.MAX_OBJECT_SIZE + 1L)).isFalse();
    }

    @Test
    void keepsProjectCapacityLargeEnoughForTheConfiguredQueueObject() {
        StorageObjectificationQueueCapacityPolicy policy =
            new StorageObjectificationQueueCapacityPolicy();

        assertThat(policy.maximumBytesPerProject(ObjectWriteArgs.MAX_OBJECT_SIZE))
            .isEqualTo(ObjectWriteArgs.MAX_OBJECT_SIZE);
    }
}
