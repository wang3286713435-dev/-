package com.zhuoyu.delivery.mobile.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectCipher;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class JdbcMobileProviderSubjectRecorderTest {

    @Test
    void storesOnlyEncryptedProviderSubjectOnTheExistingAuthoritativeBinding() {
        var dataSource = new EmbeddedDatabaseBuilder()
            .setType(EmbeddedDatabaseType.H2)
            .build();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
            CREATE TABLE collab_provider_identity_bindings (
                id BIGINT PRIMARY KEY,
                provider VARCHAR(32) NOT NULL,
                tenant_key VARCHAR(128) NOT NULL,
                subject_hash VARCHAR(64) NOT NULL,
                subject_ciphertext VARBINARY(1024),
                subject_cipher_version SMALLINT,
                user_id BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL,
                last_seen_at TIMESTAMP
            )
            """);
        jdbc.update("""
            INSERT INTO collab_provider_identity_bindings (
                id, provider, tenant_key, subject_hash,
                user_id, status
            ) VALUES (
                1, 'WECHAT_MINIPROGRAM', 'candidate-app', ?,
                42, 'ACTIVE'
            )
            """, "a".repeat(64));
        CollaborationMessagingNotificationProperties properties =
            new CollaborationMessagingNotificationProperties();
        properties.setSubjectEncryptionKey("candidate-key");
        ProviderSubjectCipher cipher = new ProviderSubjectCipher(properties);
        JdbcMobileProviderSubjectRecorder recorder = new JdbcMobileProviderSubjectRecorder(
            new NamedParameterJdbcTemplate(dataSource),
            cipher
        );

        recorder.record(
            "candidate-app",
            "a".repeat(64),
            42L,
            "openid-sensitive"
        );

        byte[] encrypted = jdbc.queryForObject("""
            SELECT subject_ciphertext
            FROM collab_provider_identity_bindings
            WHERE id = 1
            """, byte[].class);
        Short version = jdbc.queryForObject("""
            SELECT subject_cipher_version
            FROM collab_provider_identity_bindings
            WHERE id = 1
            """, Short.class);
        assertThat(new String(encrypted, java.nio.charset.StandardCharsets.UTF_8))
            .doesNotContain("openid-sensitive");
        assertThat(cipher.decrypt(encrypted, version)).isEqualTo("openid-sensitive");
    }
}
