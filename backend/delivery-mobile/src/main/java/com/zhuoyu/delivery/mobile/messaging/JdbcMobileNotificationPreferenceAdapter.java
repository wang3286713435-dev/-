package com.zhuoyu.delivery.mobile.messaging;

import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcMobileNotificationPreferenceAdapter
    implements MobileNotificationPreferencePort {

    private static final String PROVIDER = "WECHAT_MINIPROGRAM";

    private final NamedParameterJdbcTemplate jdbc;
    private final CollaborationIdentityProperties identity;

    public JdbcMobileNotificationPreferenceAdapter(
        NamedParameterJdbcTemplate jdbc,
        CollaborationIdentityProperties identity
    ) {
        this.jdbc = jdbc;
        this.identity = identity;
    }

    @Override
    public Preference find(Long userId) {
        String tenantKey = identity.getWechat().getAppId();
        List<Preference> rows = jdbc.query("""
            SELECT COALESCE(preference.enabled, 0) AS enabled,
                   CASE WHEN binding.subject_ciphertext IS NOT NULL
                              AND binding.subject_cipher_version IS NOT NULL
                        THEN 1 ELSE 0 END AS provider_subject_bound
            FROM core_users employee
            LEFT JOIN collab_mobile_notification_preferences preference
              ON preference.user_id = employee.id
            LEFT JOIN collab_provider_identity_bindings binding
              ON binding.user_id = employee.id
             AND binding.provider = :provider
             AND binding.tenant_key = :tenantKey
             AND binding.status = 'ACTIVE'
            WHERE employee.id = :userId
              AND employee.status = 'ACTIVE'
            """, params(userId, tenantKey), (resultSet, rowNumber) -> new Preference(
                resultSet.getBoolean("enabled"),
                resultSet.getBoolean("provider_subject_bound")
            ));
        return rows.stream().findFirst().orElse(new Preference(false, false));
    }

    @Override
    public Preference update(Long userId, boolean enabled) {
        jdbc.update("""
            INSERT INTO collab_mobile_notification_preferences (user_id, enabled)
            SELECT id, :enabled
            FROM core_users
            WHERE id = :userId
              AND status = 'ACTIVE'
            ON DUPLICATE KEY UPDATE
                enabled = VALUES(enabled),
                updated_at = CURRENT_TIMESTAMP(6)
            """, params(userId, identity.getWechat().getAppId())
            .addValue("enabled", enabled));
        return find(userId);
    }

    private static MapSqlParameterSource params(Long userId, String tenantKey) {
        return new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("provider", PROVIDER)
            .addValue("tenantKey", tenantKey == null ? "" : tenantKey.trim());
    }
}
