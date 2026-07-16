package com.zhuoyu.delivery.collaboration.webauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.session.domain.LobbySession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLobbySessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

class CollaborationWebAuthServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-13T12:00:00Z");
    private static final String RAW_TOKEN = "raw-lobby-secret-that-must-never-reach-the-database";
    private static final String TOKEN_DIGEST = "hashed-lobby-secret";

    private UserAccountRepository users;
    private JdbcLobbySessionRepository sessions;
    private JdbcWorkspaceSessionRepository workspaceSessions;
    private PasswordEncoder passwordEncoder;
    private CollaborationTokenCodec tokenCodec;
    private CollaborationWebAuthService service;

    @BeforeEach
    void setUp() {
        users = mock(UserAccountRepository.class);
        sessions = mock(JdbcLobbySessionRepository.class);
        workspaceSessions = mock(JdbcWorkspaceSessionRepository.class);
        passwordEncoder = mock(PasswordEncoder.class);
        tokenCodec = mock(CollaborationTokenCodec.class);
        when(passwordEncoder.encode(any())).thenReturn("encoded-dummy-password");
        when(tokenCodec.randomToken()).thenReturn(RAW_TOKEN);
        when(tokenCodec.sha256(RAW_TOKEN)).thenReturn(TOKEN_DIGEST);
        service = new CollaborationWebAuthService(
            users,
            sessions,
            workspaceSessions,
            passwordEncoder,
            tokenCodec,
            new PhoneNumberNormalizer(),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @ParameterizedTest
    @EnumSource(UserAccountType.class)
    void passwordLoginAllowsBothAccountTypesAndPersistsOnlyTheTokenDigest(UserAccountType accountType) {
        UserAccount user = user(9L, "ACTIVE", accountType);
        when(users.findByUsernameOrPhoneNumber("13800138000")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("correct-password", user.passwordHash())).thenReturn(true);

        var result = service.passwordLogin(" 13800138000 ", "correct-password");

        assertThat(result.rawToken()).isEqualTo(RAW_TOKEN);
        assertThat(result.maxAge()).isEqualTo(java.time.Duration.ofHours(8));
        assertThat(result.session()).isEqualTo(new CollaborationWebAuthDtos.CollaborationLoginSession(
            9L,
            "项目成员",
            accountType,
            NOW.plusSeconds(8 * 60 * 60)
        ));

        ArgumentCaptor<LobbySession.New> sessionCaptor = ArgumentCaptor.forClass(LobbySession.New.class);
        verify(sessions).insert(sessionCaptor.capture());
        assertThat(sessionCaptor.getValue().tokenDigest()).isEqualTo(new TokenDigest(TOKEN_DIGEST));
        assertThat(sessionCaptor.getValue().tokenDigest().value()).doesNotContain(RAW_TOKEN);
        assertThat(sessionCaptor.getValue().userId()).isEqualTo(9L);
        assertThat(sessionCaptor.getValue().expiresAt()).isEqualTo(NOW.plusSeconds(8 * 60 * 60));
        verify(users).updateLastLoginAt(9L);
    }

    @Test
    void externalAccountCanLoginWithTheElevenDigitPhoneShownByTheWebForm() {
        UserAccount external = new UserAccount(
            19L,
            "collab_ext_hidden_username",
            "external-password-hash",
            "外部设计师",
            "ACTIVE",
            UserAccountType.COLLAB_EXTERNAL,
            "+8613800138000",
            null,
            null
        );
        when(users.findByUsernameOrPhoneNumber("13800138000")).thenReturn(Optional.empty());
        when(users.findByPhoneNumber("+8613800138000")).thenReturn(Optional.of(external));
        when(passwordEncoder.matches("correct-password", external.passwordHash())).thenReturn(true);

        var result = service.passwordLogin("13800138000", "correct-password");

        assertThat(result.session().userId()).isEqualTo(19L);
        assertThat(result.session().accountType()).isEqualTo(UserAccountType.COLLAB_EXTERNAL);
    }

    @Test
    void wrongPasswordMissingAccountAndDisabledAccountReturnOneIndistinguishableUnauthorizedError() {
        UserAccount active = user(9L, "ACTIVE", UserAccountType.COMPANY);
        when(users.findByUsernameOrPhoneNumber("wrong-password-user")).thenReturn(Optional.of(active));
        when(passwordEncoder.matches("wrong-password", active.passwordHash())).thenReturn(false);

        BusinessException wrongPassword = captureInvalidCredential(
            () -> service.passwordLogin("wrong-password-user", "wrong-password")
        );

        when(users.findByUsernameOrPhoneNumber("missing-user")).thenReturn(Optional.empty());
        when(passwordEncoder.matches("any-password", "encoded-dummy-password")).thenReturn(false);
        BusinessException missing = captureInvalidCredential(
            () -> service.passwordLogin("missing-user", "any-password")
        );

        UserAccount disabled = user(10L, "DISABLED", UserAccountType.COLLAB_EXTERNAL);
        when(users.findByUsernameOrPhoneNumber("disabled-user")).thenReturn(Optional.of(disabled));
        when(passwordEncoder.matches("correct-password", disabled.passwordHash())).thenReturn(true);
        BusinessException disabledResult = captureInvalidCredential(
            () -> service.passwordLogin("disabled-user", "correct-password")
        );

        assertThat(missing.getCode()).isEqualTo(wrongPassword.getCode());
        assertThat(missing.getMessage()).isEqualTo(wrongPassword.getMessage());
        assertThat(disabledResult.getCode()).isEqualTo(wrongPassword.getCode());
        assertThat(disabledResult.getMessage()).isEqualTo(wrongPassword.getMessage());
        verify(passwordEncoder).matches("any-password", "encoded-dummy-password");
        inOrder(passwordEncoder, sessions).verify(passwordEncoder)
            .matches("correct-password", disabled.passwordHash());
        verify(sessions, never()).insert(any());
    }

    @Test
    void requireLobbyUserUsesTheDigestAndRechecksThatTheAccountIsStillActive() {
        LobbySession lobbySession = new LobbySession(31L, 9L, NOW.plusSeconds(3600), null);
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(lobbySession));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COLLAB_EXTERNAL)));
        when(sessions.touch(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(true);

        var result = service.requireLobbyUser(RAW_TOKEN);

        assertThat(result).isEqualTo(new CollaborationWebAuthDtos.LobbyUser(9L, UserAccountType.COLLAB_EXTERNAL));
        verify(sessions).touch(new TokenDigest(TOKEN_DIGEST), NOW);
    }

    @Test
    void requireLobbyUserRejectsAConcurrentRevocationThatWinsBeforeTouch() {
        LobbySession lobbySession = new LobbySession(31L, 9L, NOW.plusSeconds(3600), null);
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(lobbySession));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COMPANY)));
        when(sessions.touch(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(false);

        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));
    }

    @Test
    void requireLobbyUserRejectsMissingExpiredRevokedOrNowDisabledSessionsUniformly() {
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.empty());
        BusinessException expiredOrRevoked = captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        LobbySession activeSession = new LobbySession(31L, 9L, NOW.plusSeconds(3600), null);
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(activeSession));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "DISABLED", UserAccountType.COMPANY)));
        BusinessException disabled = captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        BusinessException noCookie = captureInvalidSession(() -> service.requireLobbyUser(" "));

        assertThat(disabled.getCode()).isEqualTo(expiredOrRevoked.getCode());
        assertThat(disabled.getMessage()).isEqualTo(expiredOrRevoked.getMessage());
        assertThat(noCookie.getCode()).isEqualTo(expiredOrRevoked.getCode());
        assertThat(noCookie.getMessage()).isEqualTo(expiredOrRevoked.getMessage());
    }

    @Test
    void logoutRevokesTheDigestAndIsIdempotentWithoutACookie() {
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(
            new LobbySession(31L, 9L, NOW.plusSeconds(3600), null)
        ));

        service.logout(RAW_TOKEN);
        service.logout(null);

        verify(sessions).revoke(new TokenDigest(TOKEN_DIGEST), NOW);
        verify(workspaceSessions).revokeActiveForUser(9L, NOW);
    }

    private BusinessException captureInvalidCredential(Runnable call) {
        final BusinessException[] captured = new BusinessException[1];
        assertThatThrownBy(call::run)
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                captured[0] = exception;
                assertThat(exception.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
            });
        return captured[0];
    }

    private BusinessException captureInvalidSession(Runnable call) {
        final BusinessException[] captured = new BusinessException[1];
        assertThatThrownBy(call::run)
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                captured[0] = exception;
                assertThat(exception.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
            });
        return captured[0];
    }

    private UserAccount user(Long id, String status, UserAccountType accountType) {
        return new UserAccount(
            id,
            "member-" + id,
            "stored-password-hash-" + id,
            "项目成员",
            status,
            accountType,
            "13800138000",
            null,
            null
        );
    }
}
