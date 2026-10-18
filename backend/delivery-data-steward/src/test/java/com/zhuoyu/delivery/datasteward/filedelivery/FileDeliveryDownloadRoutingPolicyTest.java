package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FileDeliveryDownloadRoutingPolicyTest {

    @Test
    void routesExactlyTenMibibytesDirectlyWithoutCachePreparation() {
        FileDeliveryDownloadRoutingPolicy policy =
            new FileDeliveryDownloadRoutingPolicy(10L * 1024L * 1024L);

        assertThat(policy.decide(10L * 1024L * 1024L, false))
            .isEqualTo(FileDeliveryDownloadRoutingPolicy.Mode.DIRECT);
    }

    @Test
    void routesOneByteAboveTheThresholdToDirectDownloadAndCacheWarming() {
        FileDeliveryDownloadRoutingPolicy policy =
            new FileDeliveryDownloadRoutingPolicy(10L * 1024L * 1024L);

        assertThat(policy.decide(10L * 1024L * 1024L + 1L, false))
            .isEqualTo(FileDeliveryDownloadRoutingPolicy.Mode.DIRECT_AND_WARMING);
    }

    @Test
    void routesLargeFilesWithAnExactReadyCacheToTheCache() {
        FileDeliveryDownloadRoutingPolicy policy =
            new FileDeliveryDownloadRoutingPolicy(10L * 1024L * 1024L);

        assertThat(policy.decide(10L * 1024L * 1024L + 1L, true))
            .isEqualTo(FileDeliveryDownloadRoutingPolicy.Mode.CACHE_READY);
    }
}
