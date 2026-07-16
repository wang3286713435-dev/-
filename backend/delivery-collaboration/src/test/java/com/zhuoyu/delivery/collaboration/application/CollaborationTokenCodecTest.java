package com.zhuoyu.delivery.collaboration.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CollaborationTokenCodecTest {

    @Test
    void randomTokensAreOpaqueAndOnlyTheirHashNeedsToBeStored() {
        CollaborationTokenCodec codec = new CollaborationTokenCodec();

        String first = codec.randomToken();
        String second = codec.randomToken();

        assertThat(first).hasSizeGreaterThanOrEqualTo(43).doesNotContain("=");
        assertThat(second).isNotEqualTo(first);
        assertThat(codec.sha256(first)).isNotEqualTo(first).isEqualTo(codec.sha256(first));
        assertThat(codec.sha256(first + "tampered")).isNotEqualTo(codec.sha256(first));
        assertThat(codec.randomOAuthState()).hasSize(64).matches("[0-9a-f]{64}");
    }
}
