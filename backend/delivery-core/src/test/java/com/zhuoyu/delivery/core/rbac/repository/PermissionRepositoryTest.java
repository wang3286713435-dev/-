package com.zhuoyu.delivery.core.rbac.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class PermissionRepositoryTest {

    @Test
    void userBatchAuthorizationUsesOneCentralPermissionQuery() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        AtomicReference<String> executedSql = new AtomicReference<>();
        AtomicReference<MapSqlParameterSource> executedParameters = new AtomicReference<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<Long>>any()
        )).thenAnswer(invocation -> {
            executedSql.set(invocation.getArgument(0));
            executedParameters.set(invocation.getArgument(1));
            return List.of(9L);
        });

        List<Long> allowed = new PermissionRepository(jdbc).findAllowedUserIdsForProject(
            503L,
            List.of(8L, 9L),
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );

        assertThat(allowed).containsExactly(9L);
        assertThat(executedSql.get())
            .contains("core_users")
            .contains("core_user_project_roles")
            .contains("core_user_system_roles")
            .contains("core_organization_unit_system_roles")
            .contains("COMPANY_MANAGEMENT")
            .contains("core_user_permission_denials")
            .contains("core_user_project_denials")
            .contains("core_permissions");
        assertThat(executedParameters.get().getValue("projectId")).isEqualTo(503L);
        assertThat(executedParameters.get().getValue("userIds")).isEqualTo(List.of(8L, 9L));
        assertThat(executedParameters.get().getValue("permissionCode"))
            .isEqualTo("CHAT:VIEW:PROJECT");
        assertThat(executedParameters.get().getValue("requestedScope")).isEqualTo("PROJECT");
        verify(jdbc).query(
            anyString(),
            any(MapSqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<Long>>any()
        );
    }
}
