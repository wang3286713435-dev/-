package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;

class MessageNotificationDeliveryWorkerProfileTest {

    @Test
    void excludesWorkerFromDirectoryOnlyCandidate() {
        Profile profile = MessageNotificationDeliveryWorker.class
            .getAnnotation(Profile.class);

        assertThat(profile).isNotNull();
        assertThat(Arrays.asList(profile.value()))
            .contains("!main-directory-v82-candidate");
    }
}
