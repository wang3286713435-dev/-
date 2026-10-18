package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class DisabledCloudCacheGatewayTest {

    @Test
    void failsClosedWithoutBlockingApplicationConstruction() {
        CloudCacheGateway gateway = new DisabledCloudCacheGateway();

        assertThatThrownBy(gateway::validateConnection)
            .isInstanceOfSatisfying(BusinessException.class, error ->
                org.assertj.core.api.Assertions.assertThat(error.getCode())
                    .isEqualTo("COS_TEMPORARILY_UNAVAILABLE")
            );
    }
}
