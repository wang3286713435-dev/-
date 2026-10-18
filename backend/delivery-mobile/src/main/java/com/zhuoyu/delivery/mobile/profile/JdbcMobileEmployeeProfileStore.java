package com.zhuoyu.delivery.mobile.profile;

import java.sql.Timestamp;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcMobileEmployeeProfileStore implements MobileEmployeeProfileStore {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcMobileEmployeeProfileStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ProfileRecord> findActiveCompanyUser(Long userId) {
        return jdbc.query("""
            SELECT nickname, avatar_url, phone_verified_at,
                   organization_unit_id, position_id, position_name
            FROM core_users
            WHERE id = :userId
              AND deleted = 0
              AND status = 'ACTIVE'
              AND account_type = 'COMPANY'
            """, new MapSqlParameterSource("userId", userId), (rs, rowNum) -> new ProfileRecord(
                rs.getString("nickname"),
                rs.getString("avatar_url"),
                toInstant(rs.getTimestamp("phone_verified_at")),
                (Long) rs.getObject("organization_unit_id"),
                (Long) rs.getObject("position_id"),
                rs.getString("position_name")
            ))
            .stream()
            .findFirst();
    }

    private static java.time.Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
