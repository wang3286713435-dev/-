package com.zhuoyu.delivery.mobile.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MobileTokenCodecTest {

    private final MobileTokenCodec codec = new MobileTokenCodec();

    @Test
    void issuesOpaqueUrlSafeTokensAndPersistsOnlyStableDigests() {
        String first = codec.issue();
        String second = codec.issue();

        assertThat(first).matches("[A-Za-z0-9_-]{43}");
        assertThat(second).matches("[A-Za-z0-9_-]{43}").isNotEqualTo(first);
        assertThat(codec.digest(first))
            .matches("[A-Za-z0-9_-]{43}")
            .isEqualTo(codec.digest(first))
            .isNotEqualTo(first);
    }
}
