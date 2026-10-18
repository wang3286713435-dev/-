package com.zhuoyu.delivery.datasteward.filedelivery;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class FileDeliveryCloudCacheConfiguration {

    @Bean
    CloudCacheGateway cloudCacheGateway(FileDeliveryProperties properties) {
        if (!properties.isEnabled()
            || !properties.getCos().isEnabled()
            || !properties.getCos().hasCompleteCredentials()) {
            return new DisabledCloudCacheGateway();
        }
        return TencentCosCacheGateway.create(properties);
    }
}
