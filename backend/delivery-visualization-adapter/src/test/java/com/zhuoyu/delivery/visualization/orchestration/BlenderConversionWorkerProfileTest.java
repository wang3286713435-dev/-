package com.zhuoyu.delivery.visualization.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;

class BlenderConversionWorkerProfileTest {

    @Test
    void excludesWorkerFromDirectoryOnlyCandidate() {
        Profile profile = BlenderConversionWorker.class.getAnnotation(Profile.class);

        assertThat(profile).isNotNull();
        assertThat(Arrays.asList(profile.value()))
            .contains("!main-directory-v82-candidate");
    }
}
