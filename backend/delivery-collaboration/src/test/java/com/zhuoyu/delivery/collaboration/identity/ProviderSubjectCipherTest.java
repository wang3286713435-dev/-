package com.zhuoyu.delivery.collaboration.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import org.junit.jupiter.api.Test;

class ProviderSubjectCipherTest {

    @Test
    void encryptsProviderSubjectWithoutPersistingPlaintext() {
        ProviderSubjectCipher cipher = cipher("candidate-key-a");

        ProviderSubjectCipher.EncryptedSubject encrypted = cipher.encrypt("openid-sensitive-value");

        assertThat(encrypted.version()).isEqualTo((short) 1);
        assertThat(new String(encrypted.ciphertext(), java.nio.charset.StandardCharsets.UTF_8))
            .doesNotContain("openid-sensitive-value");
        assertThat(cipher.decrypt(encrypted.ciphertext(), encrypted.version()))
            .isEqualTo("openid-sensitive-value");
    }

    @Test
    void rejectsCiphertextFromAnotherServerKey() {
        ProviderSubjectCipher.EncryptedSubject encrypted =
            cipher("candidate-key-a").encrypt("openid-sensitive-value");

        assertThatThrownBy(() ->
            cipher("candidate-key-b").decrypt(encrypted.ciphertext(), encrypted.version())
        ).isInstanceOf(IllegalArgumentException.class);
    }

    private static ProviderSubjectCipher cipher(String key) {
        CollaborationMessagingNotificationProperties properties =
            new CollaborationMessagingNotificationProperties();
        properties.setSubjectEncryptionKey(key);
        return new ProviderSubjectCipher(properties);
    }
}
