package com.zhuoyu.delivery.core.auth.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.domain.WebSession;
import java.sql.Timestamp;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.RowMapper;

class JdbcWebSessionStoreTest {

    @Test
    void currentLogoutDelegatesToTheUnifiedCrossSystemRevocation() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        JdbcUnifiedSessionRevocationRepository revocations =
            mock(JdbcUnifiedSessionRevocationRepository.class);
        Instant now = Instant.parse("2026-07-28T08:00:00Z");
        when(revocations.revokeCurrentSid("sid-root", 9L, now, "USER_LOGOUT"))
            .thenReturn(true);
        JdbcWebSessionStore store = new JdbcWebSessionStore(jdbc, revocations);

        assertThat(store.revokeCurrent("sid-root", 9L, now, "USER_LOGOUT"))
            .isTrue();

        verify(revocations).revokeCurrentSid("sid-root", 9L, now, "USER_LOGOUT");
        verify(jdbc, never()).update(anyString(), any(SqlParameterSource.class));
    }

    @Test
    void claimsOnlyTheMatchingActiveUnexpiredSessionAndTouchesItsActivityTime() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        JdbcWebSessionStore store = new JdbcWebSessionStore(jdbc);
        Instant now = Instant.parse("2026-07-28T08:00:00Z");
        when(jdbc.query(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<Long>>any()
        )).thenReturn(java.util.List.of(9L));
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);

        boolean claimed = store.claimIfActive("sid-root", 9L, 7L, now);

        assertThat(claimed).isTrue();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> parameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).update(sql.capture(), parameters.capture());
        assertThat(sql.getValue())
            .contains("SET last_seen_at = :now")
            .contains("updated_at = :now")
            .contains("session_id = :sessionId")
            .contains("user_id = :userId")
            .contains("account_auth_version = :accountAuthVersion")
            .contains("status = 'ACTIVE'")
            .contains("expires_at > :now")
            .doesNotContain("refresh_token_hash =")
            .doesNotContain("expires_at =");
        assertThat(parameters.getValue().getValue("sessionId")).isEqualTo("sid-root");
        assertThat(parameters.getValue().getValue("userId")).isEqualTo(9L);
        assertThat(parameters.getValue().getValue("accountAuthVersion")).isEqualTo(7L);
        assertThat(parameters.getValue().getValue("now")).isEqualTo(Timestamp.from(now));
    }

    @Test
    void rejectsTheClaimWhenNoActiveSessionRowMatches() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        JdbcWebSessionStore store = new JdbcWebSessionStore(jdbc);
        when(jdbc.query(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<Long>>any()
        )).thenReturn(java.util.List.of(9L));
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(0);

        boolean claimed = store.claimIfActive(
            "sid-root",
            9L,
            7L,
            Instant.parse("2026-07-28T08:00:00Z")
        );

        assertThat(claimed).isFalse();
    }

    @Test
    void createsDirectCollaborationSessionWithoutARefreshTokenHash() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        JdbcWebSessionStore store = new JdbcWebSessionStore(jdbc);
        String sessionId = "sid1234567890123456789012345678901234567890";

        assertThatCode(() -> store.create(new WebSession(
            sessionId,
            9L,
            7L,
            null,
            WebSession.ACTIVE,
            Instant.parse("2026-07-28T06:00:00Z")
        ))).doesNotThrowAnyException();

        ArgumentCaptor<SqlParameterSource> parameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).update(anyString(), parameters.capture());
        assertThat(parameters.getValue().getValue("sessionId")).isEqualTo(sessionId);
        assertThat(parameters.getValue().getValue("refreshTokenHash")).isNull();
    }

    @Test
    void extendsActiveUnexpiredSessionAndUpdatesActivityTimestamps() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        JdbcWebSessionStore store = new JdbcWebSessionStore(jdbc);
        Instant now = Instant.parse("2026-07-28T08:00:00Z");
        Instant extended = now.plusSeconds(7 * 24 * 60 * 60L);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);

        boolean updated = store.extendIfActive("sid-root", 9L, 7L, extended, now);

        assertThat(updated).isTrue();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> parameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).update(sql.capture(), parameters.capture());
        assertThat(sql.getValue())
            .contains("SET expires_at = CASE WHEN expires_at < :newExpiresAt")
            .contains("last_seen_at = :now")
            .contains("updated_at = :now")
            .contains("status = 'ACTIVE'")
            .contains("expires_at > :now");
        assertThat(parameters.getValue().getValue("sessionId")).isEqualTo("sid-root");
        assertThat(parameters.getValue().getValue("userId")).isEqualTo(9L);
        assertThat(parameters.getValue().getValue("accountAuthVersion")).isEqualTo(7L);
        assertThat(parameters.getValue().getValue("newExpiresAt")).isEqualTo(Timestamp.from(extended));
        assertThat(parameters.getValue().getValue("now")).isEqualTo(Timestamp.from(now));

        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(0);
        assertThat(store.extendIfActive("sid-root", 9L, 7L, extended, now)).isFalse();
    }
}
