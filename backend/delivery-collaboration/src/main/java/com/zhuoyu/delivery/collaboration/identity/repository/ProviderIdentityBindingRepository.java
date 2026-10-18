package com.zhuoyu.delivery.collaboration.identity.repository;

import com.zhuoyu.delivery.collaboration.identity.CollaborationIdentityProvider;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ProviderIdentityBindingRepository {

    private static final RowMapper<IdentityBinding> ROW_MAPPER = ProviderIdentityBindingRepository::map;
    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ProviderIdentityBindingRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<IdentityBinding> find(
        CollaborationIdentityProvider provider,
        String tenantKey,
        String subjectHash
    ) {
        String sql = """
            SELECT id, provider, tenant_key, subject_hash, user_id, bound_via, status, last_seen_at, created_by
            FROM collab_provider_identity_bindings
            WHERE provider = :provider AND tenant_key = :tenantKey AND subject_hash = :subjectHash
            """;
        List<IdentityBinding> rows = jdbcTemplate.query(sql, new MapSqlParameterSource()
            .addValue("provider", provider.name())
            .addValue("tenantKey", tenantKey)
            .addValue("subjectHash", subjectHash), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public Optional<IdentityBinding> findByUser(
        CollaborationIdentityProvider provider,
        String tenantKey,
        Long userId
    ) {
        String sql = """
            SELECT id, provider, tenant_key, subject_hash, user_id, bound_via, status, last_seen_at, created_by
            FROM collab_provider_identity_bindings
            WHERE provider = :provider AND tenant_key = :tenantKey AND user_id = :userId
            """;
        List<IdentityBinding> rows = jdbcTemplate.query(sql, new MapSqlParameterSource()
            .addValue("provider", provider.name())
            .addValue("tenantKey", tenantKey)
            .addValue("userId", userId), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public void insert(NewBinding binding) {
        String sql = """
            INSERT INTO collab_provider_identity_bindings (
                provider, tenant_key, subject_hash, user_id, bound_via,
                status, last_seen_at, created_by
            ) VALUES (
                :provider, :tenantKey, :subjectHash, :userId, :boundVia,
                'ACTIVE', :lastSeenAt, :createdBy
            )
            """;
        jdbcTemplate.update(sql, new MapSqlParameterSource()
            .addValue("provider", binding.provider().name())
            .addValue("tenantKey", binding.tenantKey())
            .addValue("subjectHash", binding.subjectHash())
            .addValue("userId", binding.userId())
            .addValue("boundVia", binding.boundVia())
            .addValue("lastSeenAt", Timestamp.from(binding.lastSeenAt()))
            .addValue("createdBy", binding.createdBy()));
    }

    public void touch(Long id, Instant lastSeenAt) {
        jdbcTemplate.update("""
            UPDATE collab_provider_identity_bindings
            SET last_seen_at = :lastSeenAt
            WHERE id = :id AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("lastSeenAt", Timestamp.from(lastSeenAt)));
    }

    private static IdentityBinding map(ResultSet resultSet, int rowNum) throws SQLException {
        Timestamp lastSeen = resultSet.getTimestamp("last_seen_at");
        return new IdentityBinding(
            resultSet.getLong("id"),
            CollaborationIdentityProvider.valueOf(resultSet.getString("provider")),
            resultSet.getString("tenant_key"),
            resultSet.getString("subject_hash"),
            resultSet.getLong("user_id"),
            resultSet.getString("bound_via"),
            resultSet.getString("status"),
            lastSeen == null ? null : lastSeen.toInstant(),
            (Long) resultSet.getObject("created_by")
        );
    }

    public record IdentityBinding(
        Long id,
        CollaborationIdentityProvider provider,
        String tenantKey,
        String subjectHash,
        Long userId,
        String boundVia,
        String status,
        Instant lastSeenAt,
        Long createdBy
    ) {
    }

    public record NewBinding(
        CollaborationIdentityProvider provider,
        String tenantKey,
        String subjectHash,
        Long userId,
        String boundVia,
        Instant lastSeenAt,
        Long createdBy
    ) {
    }
}
