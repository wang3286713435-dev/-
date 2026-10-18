package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class BimLwV2RetryPropertiesTest {

    @Test
    void applicationConfigurationKeepsRetryExplicitlyDisabledByDefault()
        throws Exception {
        try (var input = getClass().getResourceAsStream("/application.yml")) {
            assertThat(input).isNotNull();
            String source = new String(
                input.readAllBytes(),
                StandardCharsets.UTF_8
            );
            assertThat(source)
                .contains(
                    "retry: ${DELIVERY_BIM_LW_ACTIVATION_RETRY:false}",
                    "retry:",
                    "max-attempts: ${DELIVERY_BIM_LW_RETRY_MAX_ATTEMPTS:3}",
                    "initial-backoff: ${DELIVERY_BIM_LW_RETRY_INITIAL_BACKOFF:PT1M}"
                )
                .doesNotContain(
                    "BIM_LW_RETRY_ENABLED",
                    "DELIVERY_BIM_LW_RETRY_ENABLED"
                );
        }
    }

    @Test
    void defaultsToDisabledAndBuildsOneBoundedRetryRequest() {
        BimLwV2RetryProperties properties = new BimLwV2RetryProperties();

        assertThat(properties.retryRequest().maxJobs()).isEqualTo(8);
        assertThat(properties.retryRequest().maxAttempts()).isEqualTo(3);
        assertThat(properties.retryRequest().initialBackoff())
            .isEqualTo(Duration.ofMinutes(1));
        assertThat(properties.retryRequest().maxBackoff())
            .isEqualTo(Duration.ofHours(1));

        properties.setMaxAttempts(1);
        assertThatIllegalStateException()
            .isThrownBy(properties::validate)
            .withMessageContaining("max-attempts");
    }
}
