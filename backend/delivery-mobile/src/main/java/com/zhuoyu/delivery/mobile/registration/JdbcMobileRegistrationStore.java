package com.zhuoyu.delivery.mobile.registration;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcMobileRegistrationStore implements MobileRegistrationStore {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcMobileRegistrationStore(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Optional<IntentRecord> findIntentForUpdate(String tokenHash) {
        List<IntentRecord> rows = jdbcTemplate.query("""
            SELECT id, provider, tenant_key, subject_hash, phone_number, status, expires_at
            FROM mobile_registration_intents
            WHERE token_hash = :tokenHash
            FOR UPDATE
            """, new MapSqlParameterSource("tokenHash", tokenHash), JdbcMobileRegistrationStore::mapIntent);
        return rows.stream().findFirst();
    }

    @Override
    public void revokeIssuedIntents(String provider, String tenantKey, String subjectHash, java.time.Instant now) {
        jdbcTemplate.update("""
            UPDATE mobile_registration_intents
            SET status = 'REVOKED'
            WHERE provider = :provider
              AND tenant_key = :tenantKey
              AND subject_hash = :subjectHash
              AND status = 'ISSUED'
            """, new MapSqlParameterSource()
            .addValue("provider", provider)
            .addValue("tenantKey", tenantKey)
            .addValue("subjectHash", subjectHash));
    }

    @Override
    public void insertIntent(NewIntent command) {
        jdbcTemplate.update("""
            INSERT INTO mobile_registration_intents (
                token_hash, provider, tenant_key, subject_hash, phone_number,
                status, expires_at, created_at
            ) VALUES (
                :tokenHash, :provider, :tenantKey, :subjectHash, :phoneNumber,
                'ISSUED', :expiresAt, :now
            )
            """, new MapSqlParameterSource()
            .addValue("tokenHash", command.tokenHash())
            .addValue("provider", command.provider())
            .addValue("tenantKey", command.tenantKey())
            .addValue("subjectHash", command.subjectHash())
            .addValue("phoneNumber", command.phoneNumber())
            .addValue("expiresAt", Timestamp.from(command.expiresAt()))
            .addValue("now", Timestamp.from(command.now())));
    }

    @Override
    public Long insert(NewRegistration command) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO mobile_employee_registrations (
                provider, tenant_key, subject_hash, phone_number,
                real_name, nickname, department_application, password_hash,
                state, status_token_hash, submitted_at
            ) VALUES (
                :provider, :tenantKey, :subjectHash, :phoneNumber,
                :realName, :nickname, :departmentApplication, :passwordHash,
                :state, :statusTokenHash, :submittedAt
            )
            """, new MapSqlParameterSource()
            .addValue("provider", command.provider())
            .addValue("tenantKey", command.tenantKey())
            .addValue("subjectHash", command.subjectHash())
            .addValue("phoneNumber", command.phoneNumber())
            .addValue("realName", command.realName())
            .addValue("nickname", command.nickname())
            .addValue("departmentApplication", command.departmentApplication())
            .addValue("passwordHash", command.passwordHash())
            .addValue("state", command.state())
            .addValue("statusTokenHash", command.statusTokenHash())
            .addValue("submittedAt", Timestamp.from(command.submittedAt())), keyHolder, new String[] {"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "registration id").longValue();
    }

    @Override
    public void markIntentConsumed(Long intentId, java.time.Instant consumedAt) {
        int updated = jdbcTemplate.update("""
            UPDATE mobile_registration_intents
            SET status = 'CONSUMED', consumed_at = :consumedAt
            WHERE id = :intentId AND status = 'ISSUED'
            """, new MapSqlParameterSource()
            .addValue("intentId", intentId)
            .addValue("consumedAt", Timestamp.from(consumedAt)));
        if (updated != 1) {
            throw new IllegalStateException("registration intent was concurrently consumed");
        }
    }

    @Override
    public Optional<RegistrationRecord> findByIdentity(String provider, String tenantKey, String subjectHash) {
        return findRegistration("""
            provider = :provider AND tenant_key = :tenantKey AND subject_hash = :subjectHash
            """, new MapSqlParameterSource()
            .addValue("provider", provider)
            .addValue("tenantKey", tenantKey)
            .addValue("subjectHash", subjectHash));
    }

    @Override
    public Optional<RegistrationRecord> findByStatusTokenHash(String statusTokenHash) {
        return findRegistration(
            "status_token_hash = :statusTokenHash",
            new MapSqlParameterSource("statusTokenHash", statusTokenHash)
        );
    }

    private Optional<RegistrationRecord> findRegistration(String predicate, MapSqlParameterSource parameters) {
        String sql = """
            SELECT id, provider, tenant_key, subject_hash, phone_number,
                   real_name, nickname, department_application, state,
                   rejection_reason, approved_user_id, submitted_at, decided_at
            FROM mobile_employee_registrations
            WHERE %s
            """.formatted(predicate);
        List<RegistrationRecord> rows = jdbcTemplate.query(
            sql,
            parameters,
            JdbcMobileRegistrationStore::mapRegistration
        );
        return rows.stream().findFirst();
    }

    private static IntentRecord mapIntent(ResultSet resultSet, int rowNum) throws SQLException {
        return new IntentRecord(
            resultSet.getLong("id"),
            resultSet.getString("provider"),
            resultSet.getString("tenant_key"),
            resultSet.getString("subject_hash"),
            resultSet.getString("phone_number"),
            resultSet.getString("status"),
            resultSet.getTimestamp("expires_at").toInstant()
        );
    }

    private static RegistrationRecord mapRegistration(ResultSet resultSet, int rowNum) throws SQLException {
        Timestamp decidedAt = resultSet.getTimestamp("decided_at");
        return new RegistrationRecord(
            resultSet.getLong("id"),
            resultSet.getString("provider"),
            resultSet.getString("tenant_key"),
            resultSet.getString("subject_hash"),
            resultSet.getString("phone_number"),
            resultSet.getString("real_name"),
            resultSet.getString("nickname"),
            resultSet.getString("department_application"),
            resultSet.getString("state"),
            resultSet.getString("rejection_reason"),
            resultSet.getObject("approved_user_id") == null ? null : resultSet.getLong("approved_user_id"),
            resultSet.getTimestamp("submitted_at").toInstant(),
            decidedAt == null ? null : decidedAt.toInstant()
        );
    }
}
