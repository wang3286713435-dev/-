package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FileDeliveryCloudCacheConfigurationTest {

    @Test
    void missingPrivateConfigurationSelectsDisabledGateway() {
        FileDeliveryProperties properties = new FileDeliveryProperties();
        properties.setEnabled(true);
        properties.getCos().setEnabled(true);

        CloudCacheGateway gateway = new FileDeliveryCloudCacheConfiguration()
            .cloudCacheGateway(properties);

        assertThat(gateway).isInstanceOf(DisabledCloudCacheGateway.class);
    }
}
