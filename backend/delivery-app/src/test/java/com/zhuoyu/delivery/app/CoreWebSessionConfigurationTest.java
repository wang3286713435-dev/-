package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CoreWebSessionConfigurationTest {

    @Test
    void keepsAccessTokensShortLivedAndBothTokenTtlsDeployConfigurable()
        throws IOException {
        String yaml;
        try (var input = getClass().getResourceAsStream("/application.yml")) {
            assertThat(input).isNotNull();
            yaml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(yaml)
            .contains(
                "access-token-ttl: ${DELIVERY_JWT_ACCESS_TOKEN_TTL:PT15M}"
            )
            .contains(
                "refresh-token-ttl: ${DELIVERY_JWT_REFRESH_TOKEN_TTL:P7D}"
            )
            .doesNotContain("access-token-ttl: PT30M");
    }
}
