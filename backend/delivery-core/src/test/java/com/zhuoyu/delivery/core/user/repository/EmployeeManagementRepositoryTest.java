package com.zhuoyu.delivery.core.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.KeyHolder;

class EmployeeManagementRepositoryTest {

    @Test
    void adminCreatedEmployeeIsExplicitlyInsertedAsCompanyAccount() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        when(jdbcTemplate.update(anyString(), any(MapSqlParameterSource.class), any(KeyHolder.class)))
            .thenAnswer(invocation -> {
                executedSql.set(invocation.getArgument(0));
                return 1;
            });

        new EmployeeManagementRepository(jdbcTemplate).insertEmployee(
            "employee",
            "13800138000",
            "hash",
            "员工",
            "项目部",
            42L,
            1L
        );

        assertThat(executedSql.get())
            .contains("account_type")
            .contains("organization_unit_id")
            .contains("'COMPANY'");
    }

    @Test
    void softDeleteReleasesTheActiveIdentityNamespaceWithTheUserIdToken() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        List<String> executedSql = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                executedSql.add(invocation.getArgument(0));
                return 1;
            });

        new EmployeeManagementRepository(jdbcTemplate).softDeleteUser(42L, 1L);

        assertThat(executedSql).hasSize(2);
        assertThat(executedSql.getFirst())
            .contains("deleted = 1")
            .contains("delete_token = id");
    }
}
