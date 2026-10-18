package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class CloudCacheSignedUrlPolicyTest {

    private final CloudCacheSignedUrlPolicy policy = new CloudCacheSignedUrlPolicy(
        Clock.fixed(Instant.parse("2026-08-11T00:00:00Z"), ZoneOffset.UTC)
    );

    @Test
    void limitsSignedGetToFiveMinutes() {
        assertThat(policy.expiresAt(Duration.ofMinutes(5)))
            .isEqualTo(Instant.parse("2026-08-11T00:05:00Z"));

        assertThatThrownBy(() -> policy.expiresAt(Duration.ofMinutes(5).plusMillis(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.expiresAt(Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
