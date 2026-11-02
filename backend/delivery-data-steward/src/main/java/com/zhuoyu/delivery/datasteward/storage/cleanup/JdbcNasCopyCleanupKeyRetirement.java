package com.zhuoyu.delivery.datasteward.storage.cleanup;

import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Retirement remains effective even while new cleanup commands are disabled. */
@Component
public final class JdbcNasCopyCleanupKeyRetirement implements NasCopyCleanupKeyRetirementPort {
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcNasCopyCleanupKeyRetirement(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public boolean retired(String provider, String bucket, String objectKey) {
        String digest = NasCopyCleanupPolicy.keyDigest(provider,bucket,objectKey);
        try {
            return !jdbc.query("""
            SELECT provider,bucket,object_key FROM data_nas_copy_cleanup_items
            WHERE key_digest=:digest AND status='ABSENT_CONFIRMED'
            """, Map.of("digest",digest), (rs,index) -> {
                NasCopyCleanupPolicy.require(provider.equals(rs.getString("provider"))
                    && bucket.equals(rs.getString("bucket")) && objectKey.equals(rs.getString("object_key")),
                    "NAS_COPY_KEY_IDENTITY_CHANGED");
                return Boolean.TRUE;
            }).isEmpty();
        } catch (org.springframework.dao.DataAccessException unavailable) {
            throw NasCopyCleanupPolicy.rejected("NAS_COPY_RETIREMENT_UNAVAILABLE");
        }
    }
}
