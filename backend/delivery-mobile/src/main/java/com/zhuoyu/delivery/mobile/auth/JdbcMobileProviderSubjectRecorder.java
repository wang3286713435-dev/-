package com.zhuoyu.delivery.mobile.auth;

import com.zhuoyu.delivery.collaboration.identity.CollaborationIdentityProvider;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectCipher;
import java.sql.Types;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class JdbcMobileProviderSubjectRecorder implements MobileProviderSubjectRecorder {

    private final NamedParameterJdbcTemplate jdbc;
    private final ProviderSubjectCipher cipher;

    public JdbcMobileProviderSubjectRecorder(
        NamedParameterJdbcTemplate jdbc,
        ProviderSubjectCipher cipher
    ) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    public void record(
        String tenantKey,
        String subjectHash,
        Long userId,
        String providerSubject
    ) {
        if (!cipher.isConfigured()) {
            return;
        }
        ProviderSubjectCipher.EncryptedSubject encrypted = cipher.encrypt(providerSubject);
        int updated = jdbc.update("""
            UPDATE collab_provider_identity_bindings
            SET subject_ciphertext = :ciphertext,
                subject_cipher_version = :cipherVersion,
                last_seen_at = CURRENT_TIMESTAMP(6)
            WHERE provider = :provider
              AND tenant_key = :tenantKey
              AND subject_hash = :subjectHash
              AND user_id = :userId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("ciphertext", encrypted.ciphertext(), Types.VARBINARY)
            .addValue("cipherVersion", encrypted.version())
            .addValue("provider", CollaborationIdentityProvider.WECHAT_MINIPROGRAM.name())
            .addValue("tenantKey", tenantKey)
            .addValue("subjectHash", subjectHash)
            .addValue("userId", userId));
        if (updated != 1) {
            throw new IllegalStateException("Active provider identity binding was not found");
        }
    }
}
