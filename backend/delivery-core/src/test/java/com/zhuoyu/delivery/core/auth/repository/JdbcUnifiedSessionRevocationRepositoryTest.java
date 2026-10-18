package com.zhuoyu.delivery.core.auth.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class JdbcUnifiedSessionRevocationRepositoryTest {

    @Test
    void accountRevocationBumpsVersionEvenForSoftDeletedRowsAndRevokesEverySessionFamily() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<Long>>any()
        )).thenReturn(List.of(9L), List.of(10L));
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        var repository = new JdbcUnifiedSessionRevocationRepository(jdbc);

        assertThat(repository.revokeAllForUser(
            9L,
            1L,
            Instant.parse("2026-07-28T08:00:00Z"),
            "ACCOUNT_DISABLED"
        )).isTrue();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(11)).update(sql.capture(), any(SqlParameterSource.class));
        List<String> statements = sql.getAllValues();
        assertThat(statements.get(0)).contains("UPDATE collab_launch_tickets");
        assertThat(statements.get(1)).contains("UPDATE core_users");
        assertThat(indexOfUpdate(statements, "collab_launch_tickets"))
            .isLessThan(indexOfUpdate(statements, "collab_lobby_sessions"));
        assertThat(indexOfUpdate(statements, "collab_lobby_sessions"))
            .isLessThan(indexOfUpdate(statements, "collab_workspace_sessions"));
        assertThat(indexOfUpdate(statements, "collab_workspace_sessions"))
            .isLessThan(indexOfUpdate(statements, "collab_viewer_sessions"));
        assertThat(indexOfUpdate(statements, "collab_viewer_sessions"))
            .isLessThan(indexOfUpdate(statements, "collab_asset_access_sessions"));
        assertThat(indexOfUpdate(statements, "collab_asset_access_sessions"))
            .isLessThan(indexOfUpdate(statements, "collab_model_upload_sessions"));
        assertThat(statements)
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE core_users")
                .contains("auth_version = auth_version + 1")
                .doesNotContain("deleted = 0"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE core_user_web_sessions")
                .contains("refresh_token_hash = NULL")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE core_user_web_session_csrf_nonces")
                .contains("SELECT session_id")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE mobile_device_sessions")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_project_members")
                .contains("auth_version = auth_version + 1")
                .contains("messaging_episode_auth_version = auth_version + 1")
                .contains("messaging_episode_auth_version <> auth_version"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_launch_tickets")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_lobby_sessions")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_workspace_sessions")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_viewer_sessions")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_asset_access_sessions")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_model_upload_sessions")
                .contains("user_id = :userId"));
    }

    @Test
    void invalidCurrentSidCannotMutateRowsBecauseEveryChildUpdateIsRootScoped() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<String>>any()
        )).thenReturn(List.of());
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(0);
        var repository = new JdbcUnifiedSessionRevocationRepository(jdbc);

        assertThat(repository.revokeCurrentSid(
            "sid-not-owned",
            9L,
            Instant.parse("2026-07-28T08:00:00Z"),
            "USER_LOGOUT"
        )).isFalse();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(0)).update(sql.capture(), any(SqlParameterSource.class));
        List<String> statements = sql.getAllValues();
        assertThat(statements).isEmpty();
    }

    @Test
    void currentTerminalRevokesOnlyRowsBoundToItsSid() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<String>>any()
        )).thenReturn(List.of("sid-current"));
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        var repository = new JdbcUnifiedSessionRevocationRepository(jdbc);
        Instant now = Instant.parse("2026-07-28T08:00:00Z");

        assertThat(repository.revokeCurrentSid(
            "sid-current",
            9L,
            now,
            "USER_LOGOUT"
        )).isTrue();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(8)).update(sql.capture(), any(SqlParameterSource.class));
        List<String> statements = sql.getAllValues();
        assertThat(statements.getFirst())
            .contains("UPDATE collab_launch_tickets")
            .contains("web_session_id = :sessionId");
        assertThat(statements.getLast())
            .contains("UPDATE core_user_web_sessions")
            .contains("session_id = :sessionId")
            .contains("user_id = :userId")
            .contains("refresh_token_hash = NULL");
        assertThat(indexOfUpdate(statements, "collab_launch_tickets"))
            .isLessThan(indexOfUpdate(statements, "collab_lobby_sessions"));
        assertThat(indexOfUpdate(statements, "collab_lobby_sessions"))
            .isLessThan(indexOfUpdate(statements, "collab_workspace_sessions"));
        assertThat(indexOfUpdate(statements, "collab_workspace_sessions"))
            .isLessThan(indexOfUpdate(statements, "collab_viewer_sessions"));
        assertThat(indexOfUpdate(statements, "collab_viewer_sessions"))
            .isLessThan(indexOfUpdate(statements, "collab_asset_access_sessions"));
        assertThat(indexOfUpdate(statements, "collab_asset_access_sessions"))
            .isLessThan(indexOfUpdate(statements, "collab_model_upload_sessions"));
        assertThat(statements)
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE core_user_web_session_csrf_nonces")
                .contains("session_id = :sessionId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_launch_tickets")
                .contains("web_session_id = :sessionId")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_lobby_sessions")
                .contains("web_session_id = :sessionId")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_workspace_sessions")
                .contains("web_session_id = :sessionId")
                .contains("user_id = :userId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_viewer_sessions")
                .contains("workspace_session_id IN")
                .contains("web_session_id = :sessionId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_asset_access_sessions")
                .contains("workspace_session_id IN")
                .contains("web_session_id = :sessionId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE collab_model_upload_sessions")
                .contains("workspace_session_id IN")
                .contains("web_session_id = :sessionId"));
        assertThat(statements)
            .noneSatisfy(statement -> assertThat(statement)
                .contains("UPDATE mobile_device_sessions"));
    }

    private static int indexOfUpdate(List<String> statements, String table) {
        for (int index = 0; index < statements.size(); index += 1) {
            if (statements.get(index).contains("UPDATE " + table)) {
                return index;
            }
        }
        return -1;
    }
}
