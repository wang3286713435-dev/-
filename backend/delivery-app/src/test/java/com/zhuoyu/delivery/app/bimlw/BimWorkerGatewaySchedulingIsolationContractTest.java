package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.DeliveryApplication;
import com.zhuoyu.delivery.config.DeliverySchedulingConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

class BimWorkerGatewaySchedulingIsolationContractTest {

    @Test
    void applicationDoesNotEnableSchedulingForEveryProfile() {
        assertThat(
            DeliveryApplication.class.getAnnotation(EnableScheduling.class)
        ).isNull();
    }

    @Test
    void schedulingIsAbsentFromTheDedicatedGatewayProfile() {
        assertThat(
            DeliverySchedulingConfiguration.class.getAnnotation(
                EnableScheduling.class
            )
        ).isNotNull();

        Profile profile = DeliverySchedulingConfiguration.class.getAnnotation(
            Profile.class
        );
        assertThat(profile).isNotNull();
        assertThat(profile.value()).containsExactly("!bim-worker-gateway");
    }
}
