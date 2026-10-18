package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class FileDeliveryPropertiesTest {

    @Test
    void defaultsToDisabledWithBoundedQuotaAndFiveMinuteLinks() {
        FileDeliveryProperties properties = new FileDeliveryProperties();

        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.isWorkerEnabled()).isFalse();
        assertThat(properties.getCos().isEnabled()).isFalse();
        assertThat(properties.getQuota().getHardLimitBytes()).isEqualTo(200L * 1024 * 1024 * 1024);
        assertThat(properties.getQuota().getCleanupTriggerBytes()).isEqualTo(180L * 1024 * 1024 * 1024);
        assertThat(properties.getQuota().getCleanupTargetBytes()).isEqualTo(160L * 1024 * 1024 * 1024);
        assertThat(properties.getSignedUrlTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.getMaxConcurrentFiles()).isEqualTo(1);
        assertThat(properties.getMaxConcurrentParts()).isEqualTo(2);
        assertThat(properties.getMaxInFlightBytes()).isEqualTo(64L * 1024 * 1024);
        assertThat(properties.getMaxBytesPerSecond()).isZero();
        assertThatThrownBy(() -> properties.setSignedUrlTtl(Duration.ofMinutes(6)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsUnboundedTransferConcurrencyAndMemoryCombinations() {
        FileDeliveryProperties properties = new FileDeliveryProperties();

        assertThatThrownBy(() -> properties.setMaxConcurrentFiles(0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxConcurrentParts(5))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxInFlightBytes(15L * 1024 * 1024))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxBytesPerSecond(-1L))
            .isInstanceOf(IllegalArgumentException.class);

        properties.setPartSizeBytes(64L * 1024 * 1024);
        properties.setMaxConcurrentParts(4);
        assertThatThrownBy(properties::validateTransferLimits)
            .isInstanceOf(IllegalStateException.class);
    }
}
