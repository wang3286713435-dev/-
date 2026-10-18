package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import org.junit.jupiter.api.Test;

class FileShareTokenCodecTest {

    @Test
    void producesOpaqueTokensAndPurposeSeparatedDigests() {
        FileShareTokenCodec codec = new FileShareTokenCodec("s".repeat(48), new SecureRandom());

        String token = codec.randomToken();
        String code = codec.randomExtractCode();

        assertThat(token).hasSize(43).doesNotContain("/", "+", "=");
        assertThat(code).matches("[0-9]{6}");
        assertThat(codec.digest("public-token", token)).matches("[0-9a-f]{64}");
        assertThat(codec.digest("public-token", token))
            .isNotEqualTo(codec.digest("access-session", token));
        assertThat(codec.matches("public-token", token, codec.digest("public-token", token)))
            .isTrue();
    }

    @Test
    void refusesWeakSecretsAndWrongValues() {
        assertThatThrownBy(() -> new FileShareTokenCodec("weak", new SecureRandom()))
            .isInstanceOf(IllegalArgumentException.class);

        FileShareTokenCodec codec = new FileShareTokenCodec("k".repeat(48), new SecureRandom());
        assertThat(codec.matches("extract-code", "123456", codec.digest("extract-code", "654321")))
            .isFalse();
    }
}
