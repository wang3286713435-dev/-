package com.zhuoyu.delivery.core.user.repository;

import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class UserAccountRepository {

    private static final RowMapper<UserAccount> USER_ROW_MAPPER = UserAccountRepository::mapUser;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public UserAccountRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<UserAccount> findByUsername(String username) {
        String sql = """
            SELECT id, username, password_hash, display_name, status,
                   account_type, phone_number, department_name, last_login_at, auth_version
            FROM core_users
            WHERE username = :username AND deleted = 0
            """;
        List<UserAccount> users = jdbcTemplate.query(sql, new MapSqlParameterSource("username", username), USER_ROW_MAPPER);
        return users.stream().findFirst();
    }

    public Optional<UserAccount> findByPhoneNumber(String phoneNumber) {
        String sql = """
            SELECT id, username, password_hash, display_name, status,
                   account_type, phone_number, department_name, last_login_at, auth_version
            FROM core_users
            WHERE phone_number = :phoneNumber AND deleted = 0
            """;
        List<UserAccount> users = jdbcTemplate.query(
            sql,
            new MapSqlParameterSource("phoneNumber", phoneNumber),
            USER_ROW_MAPPER
        );
        return users.stream().findFirst();
    }

    public List<UserAccount> findActiveByPhoneNumbers(List<String> phoneNumbers) {
        if (phoneNumbers == null || phoneNumbers.isEmpty()) {
            return List.of();
        }
        String sql = """
            SELECT id, username, password_hash, display_name, status,
                   account_type, phone_number, department_name, last_login_at, auth_version
            FROM core_users
            WHERE phone_number IN (:phoneNumbers)
              AND deleted = 0
              AND status = 'ACTIVE'
            ORDER BY id
            """;
        return jdbcTemplate.query(
            sql,
            new MapSqlParameterSource("phoneNumbers", phoneNumbers),
            USER_ROW_MAPPER
        );
    }

    public Optional<UserAccount> findByUsernameOrPhoneNumber(String loginName) {
        return findByUsername(loginName)
            .or(() -> findByPhoneNumber(loginName));
    }

    public Optional<UserAccount> findById(Long id) {
        String sql = """
            SELECT id, username, password_hash, display_name, status,
                   account_type, phone_number, department_name, last_login_at, auth_version
            FROM core_users
            WHERE id = :id AND deleted = 0
            """;
        List<UserAccount> users = jdbcTemplate.query(sql, new MapSqlParameterSource("id", id), USER_ROW_MAPPER);
        return users.stream().findFirst();
    }

    /**
     * Locks the account row before any root or device session row is written.
     * Callers must revalidate the previously authenticated account snapshot
     * against the returned value while the surrounding transaction is active.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UserAccount> findByIdForUpdate(Long id) {
        String sql = """
            SELECT id, username, password_hash, display_name, status,
                   account_type, phone_number, department_name, last_login_at, auth_version
            FROM core_users
            WHERE id = :id AND deleted = 0
            FOR UPDATE
            """;
        List<UserAccount> users = jdbcTemplate.query(
            sql,
            new MapSqlParameterSource("id", id),
            USER_ROW_MAPPER
        );
        return users.stream().findFirst();
    }

    public Long insertRegisteredEmployee(
        String username,
        String phoneNumber,
        String passwordHash,
        String displayName,
        String departmentName
    ) {
        String sql = """
            INSERT INTO core_users (
                username, phone_number, password_hash, display_name,
                department_name, status, account_type, created_by, updated_by
            ) VALUES (
                :username, :phoneNumber, :passwordHash, :displayName,
                :departmentName, 'ACTIVE', 'COMPANY', NULL, NULL
            )
            """;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(sql, new MapSqlParameterSource()
            .addValue("username", username)
            .addValue("phoneNumber", phoneNumber)
            .addValue("passwordHash", passwordHash)
            .addValue("displayName", displayName)
            .addValue("departmentName", blankToNull(departmentName)), keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? null : key.longValue();
    }

    public void updateLastLoginAt(Long userId) {
        String sql = """
            UPDATE core_users
            SET last_login_at = CURRENT_TIMESTAMP,
                updated_by = :userId
            WHERE id = :userId AND deleted = 0
            """;
        jdbcTemplate.update(sql, new MapSqlParameterSource("userId", userId));
    }

    public void updateProfile(Long userId, String displayName, String departmentName) {
        String sql = """
            UPDATE core_users
            SET display_name = :displayName,
                department_name = :departmentName,
                updated_by = :userId
            WHERE id = :userId AND deleted = 0
            """;
        jdbcTemplate.update(sql, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("displayName", displayName)
            .addValue("departmentName", blankToNull(departmentName)));
    }

    public void updatePasswordHash(Long userId, String passwordHash) {
        String sql = """
            UPDATE core_users
            SET password_hash = :passwordHash,
                updated_by = :userId
            WHERE id = :userId AND deleted = 0
            """;
        jdbcTemplate.update(sql, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("passwordHash", passwordHash));
    }

    private static UserAccount mapUser(ResultSet resultSet, int rowNum) throws SQLException {
        return new UserAccount(
            resultSet.getLong("id"),
            resultSet.getString("username"),
            resultSet.getString("password_hash"),
            resultSet.getString("display_name"),
            resultSet.getString("status"),
            UserAccountType.valueOf(resultSet.getString("account_type")),
            resultSet.getString("phone_number"),
            resultSet.getString("department_name"),
            timestampToInstant(resultSet.getTimestamp("last_login_at")),
            resultSet.getLong("auth_version")
        );
    }

    private static Instant timestampToInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
