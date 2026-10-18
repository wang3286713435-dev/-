package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.security.SecureRandom;
import org.junit.jupiter.api.Test;

class FileShareDownloadUrlCipherTest {

    @Test
    void sealsSignedUrlsWithRowBoundAuthenticatedEncryption() {
        FileShareDownloadUrlCipher cipher = new FileShareDownloadUrlCipher(
            "s".repeat(48), new SecureRandom()
        );
        URI signed = URI.create(
            "https://isolated-cos.example/private.bin?sign=short-lived-secret"
        );

        String envelope = cipher.seal(signed, "share:191|access:88|request:abc");

        assertThat(envelope).doesNotContain("isolated-cos", "short-lived-secret");
        assertThat(cipher.open(envelope, "share:191|access:88|request:abc"))
            .isEqualTo(signed);
        assertThatThrownBy(() -> cipher.open(
            envelope, "share:192|access:88|request:abc"
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
