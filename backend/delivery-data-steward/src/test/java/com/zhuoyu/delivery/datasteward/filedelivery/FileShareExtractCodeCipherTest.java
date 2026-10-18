package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FileShareExtractCodeCipherTest {

    @Test
    void sealsAndOpensOnlyWithTheBoundShareAndKnownKeyVersion() {
        FileShareExtractCodeCipher cipher = new FileShareExtractCodeCipher(
            "v1", Map.of("v1", "a".repeat(64)), new SecureRandom(new byte[] {1, 2, 3})
        );

        FileShareExtractCodeCipher.Envelope envelope = cipher.seal(
            "123456", "share:503:42:opaque-share"
        );

        assertThat(envelope.keyVersion()).isEqualTo("v1");
        assertThat(envelope.ciphertext()).isNotBlank().doesNotContain("123456");
        assertThat(envelope.nonce()).isNotBlank();
        assertThat(cipher.open(envelope, "share:503:42:opaque-share")).isEqualTo("123456");
        assertThatThrownBy(() -> cipher.open(envelope, "share:503:42:other-share"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FileShareExtractCodeCipher(
            "v2", Map.of("v2", "b".repeat(64)), new SecureRandom()
        ).open(envelope, "share:503:42:opaque-share"))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
