package com.zhuoyu.delivery.core.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.KeyHolder;

@SuppressWarnings({"unchecked", "rawtypes"})
class UserAccountRepositoryTest {

    @Test
    void findByIdReadsAndMapsAccountType() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                @SuppressWarnings("unchecked")
                RowMapper<Object> rowMapper = invocation.getArgument(2);
                ResultSet resultSet = userRow("COLLAB_EXTERNAL");
                return List.of(rowMapper.mapRow(resultSet, 0));
            });

        UserAccountRepository repository = new UserAccountRepository(jdbcTemplate);

        assertThat(repository.findById(9L)).get().extracting("accountType")
            .isEqualTo(UserAccountType.COLLAB_EXTERNAL);
        assertThat(executedSql.get()).contains("account_type");
    }

    @Test
    void findByIdForUpdateUsesTheUserRowAsTheSessionLockAnchor() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                RowMapper<Object> rowMapper = invocation.getArgument(2);
                return List.of(rowMapper.mapRow(userRow("COMPANY"), 0));
            });

        var locked = new UserAccountRepository(jdbcTemplate).findByIdForUpdate(9L);

        assertThat(locked).isPresent();
        assertThat(executedSql.get())
            .contains("WHERE id = :id")
            .contains("FOR UPDATE");
    }

    @Test
    void findByUsernameSelectsAccountType() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                @SuppressWarnings("unchecked")
                RowMapper<Object> rowMapper = invocation.getArgument(2);
                return List.of(rowMapper.mapRow(userRow("COMPANY"), 0));
            });

        new UserAccountRepository(jdbcTemplate).findByUsername("manager");

        assertThat(executedSql.get()).contains("account_type");
    }

    @Test
    void findByPhoneNumberSelectsAccountType() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                @SuppressWarnings("unchecked")
                RowMapper<Object> rowMapper = invocation.getArgument(2);
                return List.of(rowMapper.mapRow(userRow("COMPANY"), 0));
            });

        new UserAccountRepository(jdbcTemplate).findByPhoneNumber("13800138000");

        assertThat(executedSql.get()).contains("account_type");
    }

    @Test
    void findActiveByPhoneNumbersFiltersDeletedAndInactiveHistory() throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                @SuppressWarnings("unchecked")
                RowMapper<Object> rowMapper = invocation.getArgument(2);
                return List.of(rowMapper.mapRow(userRow("COMPANY"), 0));
            });

        var matches = new UserAccountRepository(jdbcTemplate)
            .findActiveByPhoneNumbers(List.of("+8613800138000", "13800138000"));

        assertThat(matches).hasSize(1);
        assertThat(executedSql.get())
            .contains("phone_number IN (:phoneNumbers)")
            .contains("deleted = 0")
            .contains("status = 'ACTIVE'");
    }

    @Test
    void registeredEmployeeIsExplicitlyInsertedAsCompanyAccount() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.update(anyString(), any(MapSqlParameterSource.class), any(KeyHolder.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                return 1;
            });

        new UserAccountRepository(jdbcTemplate).insertRegisteredEmployee(
            "employee",
            "13800138000",
            "hash",
            "员工",
            "项目部"
        );

        assertThat(executedSql.get())
            .contains("account_type")
            .contains("'COMPANY'");
    }

    private ResultSet userRow(String accountType) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(9L);
        when(resultSet.getString("username")).thenReturn("visitor");
        when(resultSet.getString("password_hash")).thenReturn("hash");
        when(resultSet.getString("display_name")).thenReturn("外部参与方");
        when(resultSet.getString("status")).thenReturn("ACTIVE");
        when(resultSet.getString("account_type")).thenReturn(accountType);
        when(resultSet.getString("phone_number")).thenReturn("13800138000");
        when(resultSet.getString("department_name")).thenReturn("外部单位");
        when(resultSet.getTimestamp("last_login_at")).thenReturn(null);
        return resultSet;
    }
}
