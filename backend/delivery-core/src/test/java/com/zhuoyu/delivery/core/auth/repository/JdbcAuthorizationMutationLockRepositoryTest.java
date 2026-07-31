package com.zhuoyu.delivery.core.auth.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class JdbcAuthorizationMutationLockRepositoryTest {

    @Test
    void activeProjectLockReturnsOnlyCurrentlyAssignableRows() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(
            anyString(),
            any(SqlParameterSource.class),
            eq(Long.class)
        )).thenReturn(List.of(1L));
        JdbcAuthorizationMutationLockRepository repository =
            new JdbcAuthorizationMutationLockRepository(jdbc);

        assertThat(repository.lockActiveProjectsForShare(List.of(1L, 2L, 3L, 4L)))
            .containsExactly(1L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(
            sql.capture(),
            any(SqlParameterSource.class),
            eq(Long.class)
        );
        assertThat(sql.getValue())
            .contains("status = 'ACTIVE'", "deleted = 0", "asset_status", "FOR SHARE");
    }

    @Test
    void activeTemplateRoleLockReturnsOnlyCurrentlyAssignableRows() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(
            anyString(),
            any(SqlParameterSource.class),
            eq(Long.class)
        )).thenReturn(List.of(3L));
        JdbcAuthorizationMutationLockRepository repository =
            new JdbcAuthorizationMutationLockRepository(jdbc);

        assertThat(repository.lockActiveTemplateRolesForShare(List.of(3L, 4L)))
            .containsExactly(3L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(
            sql.capture(),
            any(SqlParameterSource.class),
            eq(Long.class)
        );
        assertThat(sql.getValue())
            .contains(
                "template_status = 'ACTIVE'",
                "template_type IN ('SYSTEM_DEFAULT', 'CUSTOM')",
                "deleted = 0",
                "FOR SHARE"
            );
    }

    @Test
    void activeCompanyUserLockReturnsOnlyCurrentlyAuthorizableRows() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(
            anyString(),
            any(SqlParameterSource.class),
            eq(Long.class)
        )).thenReturn(List.of(9L));
        JdbcAuthorizationMutationLockRepository repository =
            new JdbcAuthorizationMutationLockRepository(jdbc);

        assertThat(repository.lockActiveCompanyUsersForUpdate(List.of(9L, 10L)))
            .containsExactly(9L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(
            sql.capture(),
            any(SqlParameterSource.class),
            eq(Long.class)
        );
        assertThat(sql.getValue())
            .contains(
                "status = 'ACTIVE'",
                "account_type IN (:accountTypes)",
                "deleted = 0",
                "FOR UPDATE"
            );
    }

    @Test
    void activeInvitationUserLockAllowsOnlyExternalAccounts() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(
            anyString(),
            any(SqlParameterSource.class),
            eq(Long.class)
        )).thenReturn(List.of(9L));
        JdbcAuthorizationMutationLockRepository repository =
            new JdbcAuthorizationMutationLockRepository(jdbc);

        assertThat(repository.lockActiveInvitationUsersForUpdate(List.of(9L)))
            .containsExactly(9L);
        ArgumentCaptor<SqlParameterSource> parameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).queryForList(
            anyString(),
            parameters.capture(),
            eq(Long.class)
        );
        assertThat(parameters.getValue().getValue("accountTypes"))
            .isEqualTo(List.of("COLLAB_EXTERNAL"));
    }

    @Test
    void allActiveProjectLockReturnsTheCurrentProjectSet() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(
            anyString(),
            any(SqlParameterSource.class),
            eq(Long.class)
        )).thenReturn(List.of(1L, 7L));
        JdbcAuthorizationMutationLockRepository repository =
            new JdbcAuthorizationMutationLockRepository(jdbc);

        assertThat(repository.lockAllActiveProjectsForShare())
            .containsExactly(1L, 7L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(
            sql.capture(),
            any(SqlParameterSource.class),
            eq(Long.class)
        );
        assertThat(sql.getValue())
            .contains("status = 'ACTIVE'", "deleted = 0", "asset_status", "FOR SHARE")
            .doesNotContain("IN (:projectIds)");
    }
}
