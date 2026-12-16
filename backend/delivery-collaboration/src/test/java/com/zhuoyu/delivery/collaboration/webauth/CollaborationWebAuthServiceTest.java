package com.zhuoyu.delivery.collaboration.webauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.security.csrf.CsrfNonceService;
import com.zhuoyu.delivery.collaboration.security.csrf.IssuedCsrfNonce;
import com.zhuoyu.delivery.collaboration.session.domain.LobbySession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLobbySessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class CollaborationWebAuthServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-13T12:00:00Z");
    private static final Duration SEVEN_DAYS = Duration.ofDays(7);
    private static final Instant FRESH_EXPIRES_AT = NOW.plus(SEVEN_DAYS).minusSeconds(1800);
    private static final String RAW_TOKEN = "raw-lobby-secret-that-must-never-reach-the-database";
    private static final String TOKEN_DIGEST = "hashed-lobby-secret";

    private UserAccountRepository users;
    private JdbcLobbySessionRepository sessions;
    private JdbcWorkspaceSessionRepository workspaceSessions;
    private WebSessionStore webSessions;
    private PasswordEncoder passwordEncoder;
    private CollaborationTokenCodec tokenCodec;
    private CsrfNonceService csrfNonces;
    private CollaborationProperties properties;
    private CollaborationWebAuthService service;

    @BeforeEach
    void setUp() {
        users = mock(UserAccountRepository.class);
        sessions = mock(JdbcLobbySessionRepository.class);
        workspaceSessions = mock(JdbcWorkspaceSessionRepository.class);
        webSessions = mock(WebSessionStore.class);
        passwordEncoder = mock(PasswordEncoder.class);
        tokenCodec = mock(CollaborationTokenCodec.class);
        csrfNonces = mock(CsrfNonceService.class);
        properties = new CollaborationProperties();
        when(passwordEncoder.encode(any())).thenReturn("encoded-dummy-password");
        when(tokenCodec.randomToken()).thenReturn(RAW_TOKEN);
        when(tokenCodec.sha256(RAW_TOKEN)).thenReturn(TOKEN_DIGEST);
        when(webSessions.claimIfActive(anyString(), any(), any(), any())).thenReturn(true);
        service = new CollaborationWebAuthService(
            users,
            sessions,
            workspaceSessions,
            webSessions,
            csrfNonces,
            passwordEncoder,
            tokenCodec,
            new PhoneNumberNormalizer(),
            properties,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @AfterEach
    void resetRequestContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void lobbyValidationCommitsBeforeWorkspaceReconciliationStarts() throws Exception {
        Transactional safeRequest = CollaborationWebAuthService.class
            .getMethod("requireLobbyUser", String.class)
            .getAnnotation(Transactional.class);
        Transactional writeRequest = CollaborationWebAuthService.class
            .getMethod("requireLobbyUserAndCsrf", String.class, String.class)
            .getAnnotation(Transactional.class);

        assertThat(safeRequest).isNotNull();
        assertThat(writeRequest).isNotNull();
        assertThat(safeRequest.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
        assertThat(writeRequest.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    void csrfBearingWebAuthTransactionsUseReadCommittedIsolation() throws Exception {
        Transactional passwordLogin = CollaborationWebAuthService.class
            .getMethod("passwordLogin", String.class, String.class)
            .getAnnotation(Transactional.class);
        Transactional safeRequest = CollaborationWebAuthService.class
            .getMethod("requireLobbyUser", String.class)
            .getAnnotation(Transactional.class);
        Transactional writeRequest = CollaborationWebAuthService.class
            .getMethod("requireLobbyUserAndCsrf", String.class, String.class)
            .getAnnotation(Transactional.class);
        Transactional logout = CollaborationWebAuthService.class
            .getMethod("logout", String.class, String.class)
            .getAnnotation(Transactional.class);

        assertThat(passwordLogin.isolation()).isEqualTo(Isolation.READ_COMMITTED);
        assertThat(safeRequest.isolation()).isEqualTo(Isolation.READ_COMMITTED);
        assertThat(writeRequest.isolation()).isEqualTo(Isolation.READ_COMMITTED);
        assertThat(logout.isolation()).isEqualTo(Isolation.READ_COMMITTED);
    }

    @Test
    void passwordLoginCreatesOneRootAndBoundLobbySessionForAnActiveCompanyAccount() {
        UserAccount user = user(9L, "ACTIVE", UserAccountType.COMPANY);
        when(users.findByUsernameOrPhoneNumber("13800138000")).thenReturn(Optional.of(user));
        when(users.findByIdForUpdate(user.id())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("correct-password", user.passwordHash())).thenReturn(true);
        when(csrfNonces.issue(anyString(), eq(9L), eq(user.authVersion())))
            .thenReturn(new IssuedCsrfNonce("csrf-login-a", NOW.plusSeconds(600)));

        var result = service.passwordLogin(" 13800138000 ", "correct-password");

        assertThat(result.rawToken()).isEqualTo(RAW_TOKEN);
        assertThat(result.maxAge()).isEqualTo(SEVEN_DAYS);
        assertThat(result.session()).isEqualTo(new CollaborationWebAuthDtos.CollaborationLoginSession(
            9L,
            "项目成员",
            UserAccountType.COMPANY,
            NOW.plus(SEVEN_DAYS),
            "csrf-login-a",
            NOW.plusSeconds(600)
        ));

        ArgumentCaptor<LobbySession.New> sessionCaptor = ArgumentCaptor.forClass(LobbySession.New.class);
        ArgumentCaptor<WebSession> webSessionCaptor = ArgumentCaptor.forClass(WebSession.class);
        verify(webSessions).create(webSessionCaptor.capture());
        verify(sessions).insert(sessionCaptor.capture());
        WebSession webSession = webSessionCaptor.getValue();
        assertThat(webSession.sessionId()).isNotBlank();
        assertThat(webSession.userId()).isEqualTo(9L);
        assertThat(webSession.accountAuthVersion()).isEqualTo(user.authVersion());
        assertThat(webSession.refreshTokenHash()).isNull();
        assertThat(webSession.status()).isEqualTo(WebSession.ACTIVE);
        assertThat(webSession.expiresAt()).isEqualTo(NOW.plus(SEVEN_DAYS));
        assertThat(sessionCaptor.getValue().tokenDigest()).isEqualTo(new TokenDigest(TOKEN_DIGEST));
        assertThat(sessionCaptor.getValue().tokenDigest().value()).doesNotContain(RAW_TOKEN);
        assertThat(sessionCaptor.getValue().userId()).isEqualTo(9L);
        assertThat(sessionCaptor.getValue().webSessionId()).isEqualTo(webSession.sessionId());
        assertThat(sessionCaptor.getValue().accountAuthVersion()).isEqualTo(user.authVersion());
        assertThat(sessionCaptor.getValue().expiresAt()).isEqualTo(NOW.plus(SEVEN_DAYS));
        verify(users).updateLastLoginAt(9L);
        verify(csrfNonces).issue(
            webSession.sessionId(),
            user.id(),
            user.authVersion()
        );
        var lockOrder = inOrder(users, webSessions);
        lockOrder.verify(users).findByIdForUpdate(user.id());
        lockOrder.verify(webSessions).create(webSession);
    }

    @Test
    void externalAccountCannotUseDirectCollaborationPasswordLogin() {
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

        captureInvalidCredential(() -> service.passwordLogin("13800138000", "correct-password"));

        verify(webSessions, never()).create(any());
        verify(sessions, never()).insert(any());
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
    void requireLobbyUserRequiresTheBoundActiveRootSessionAndMatchingCompanyAccount() {
        LobbySession lobbySession = new LobbySession(
            31L,
            9L,
            "web-session-a",
            1L,
            LobbySession.COLLAB_AUDIENCE,
            FRESH_EXPIRES_AT,
            null
        );
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(lobbySession));
        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(new WebSession(
            "web-session-a",
            9L,
            1L,
            null,
            WebSession.ACTIVE,
            FRESH_EXPIRES_AT
        )));
        when(webSessions.claimIfActive("web-session-a", 9L, 1L, NOW)).thenReturn(true);
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COMPANY)));
        when(sessions.touch(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
            new MockHttpServletRequest("GET", "/api/collaboration/me/projects"),
            response
        ));

        var result = service.requireLobbyUser(RAW_TOKEN);

        assertThat(result).isEqualTo(new CollaborationWebAuthDtos.LobbyUser(
            9L,
            UserAccountType.COMPANY,
            "web-session-a",
            1L,
            FRESH_EXPIRES_AT
        ));
        var order = inOrder(webSessions, sessions);
        order.verify(webSessions).claimIfActive("web-session-a", 9L, 1L, NOW);
        order.verify(sessions).touch(new TokenDigest(TOKEN_DIGEST), NOW);
        verify(webSessions, never()).extendIfActive(anyString(), any(), any(), any(), any());
        verify(sessions, never()).touchAndExtend(any(), any(), any());
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    @Test
    void requireLobbyUserSlidesAgingRootLobbyAndCookieToSevenDays() {
        LobbySession lobbySession = boundLobbySession();
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(lobbySession));
        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(activeRootSession()));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COMPANY)));
        Instant targetExpiry = NOW.plus(SEVEN_DAYS);
        when(webSessions.extendIfActive("web-session-a", 9L, 1L, targetExpiry, NOW)).thenReturn(true);
        when(sessions.touchAndExtend(new TokenDigest(TOKEN_DIGEST), NOW, targetExpiry)).thenReturn(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
            new MockHttpServletRequest("GET", "/api/collaboration/me/projects"),
            response
        ));

        var result = service.requireLobbyUser(RAW_TOKEN);

        assertThat(result.expiresAt()).isEqualTo(targetExpiry);
        var order = inOrder(webSessions, sessions);
        order.verify(webSessions).claimIfActive("web-session-a", 9L, 1L, NOW);
        order.verify(webSessions).extendIfActive("web-session-a", 9L, 1L, targetExpiry, NOW);
        order.verify(sessions).touchAndExtend(new TokenDigest(TOKEN_DIGEST), NOW, targetExpiry);
        verify(sessions, never()).touch(any(), any());
        assertThat(response.getHeader(HttpHeaders.SET_COOKIE))
            .contains("ZHUOYU_COLLAB_LOBBY=" + RAW_TOKEN)
            .contains("Path=/api/collaboration")
            .contains("Max-Age=604800")
            .contains("HttpOnly")
            .contains("Secure")
            .contains("SameSite=Lax");
    }

    @Test
    void requireLobbyUserRejectsAConcurrentRevocationThatWinsBeforeTouch() {
        LobbySession lobbySession = new LobbySession(
            31L,
            9L,
            "web-session-a",
            1L,
            LobbySession.COLLAB_AUDIENCE,
            FRESH_EXPIRES_AT,
            null
        );
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(lobbySession));
        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(new WebSession(
            "web-session-a", 9L, 1L, null, WebSession.ACTIVE, FRESH_EXPIRES_AT
        )));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COMPANY)));
        when(sessions.touch(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(false);

        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));
        verify(sessions).touch(new TokenDigest(TOKEN_DIGEST), NOW);
    }

    @Test
    void requireLobbyUserRejectsMissingExpiredRevokedOrNowDisabledSessionsUniformly() {
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.empty());
        BusinessException expiredOrRevoked = captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        LobbySession activeSession = boundLobbySession();
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(activeSession));
        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(activeRootSession()));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "DISABLED", UserAccountType.COMPANY)));
        BusinessException disabled = captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        BusinessException noCookie = captureInvalidSession(() -> service.requireLobbyUser(" "));

        assertThat(disabled.getCode()).isEqualTo(expiredOrRevoked.getCode());
        assertThat(disabled.getMessage()).isEqualTo(expiredOrRevoked.getMessage());
        assertThat(noCookie.getCode()).isEqualTo(expiredOrRevoked.getCode());
        assertThat(noCookie.getMessage()).isEqualTo(expiredOrRevoked.getMessage());
    }

    @Test
    void requireLobbyUserRejectsMissingExpiredRevokedOrMismatchedRootSessions() {
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW))
            .thenReturn(Optional.of(boundLobbySession()));
        when(users.findById(9L)).thenReturn(Optional.of(
            user(9L, "ACTIVE", UserAccountType.COMPANY)
        ));

        when(webSessions.findActive("web-session-a")).thenReturn(Optional.empty());
        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(new WebSession(
            "web-session-a", 9L, 1L, null, WebSession.ACTIVE, NOW
        )));
        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(new WebSession(
            "web-session-a", 9L, 1L, null, "REVOKED", NOW.plusSeconds(3600)
        )));
        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(new WebSession(
            "web-session-a", 10L, 1L, null, WebSession.ACTIVE, NOW.plusSeconds(3600)
        )));
        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(new WebSession(
            "web-session-a", 9L, 2L, null, WebSession.ACTIVE, NOW.plusSeconds(3600)
        )));
        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        verify(sessions, never()).touch(any(), any());
    }

    @Test
    void requireLobbyUserRejectsExternalOrAuthVersionDriftedAccounts() {
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW))
            .thenReturn(Optional.of(boundLobbySession()));
        when(webSessions.findActive("web-session-a"))
            .thenReturn(Optional.of(activeRootSession()));

        when(users.findById(9L)).thenReturn(Optional.of(
            user(9L, "ACTIVE", UserAccountType.COLLAB_EXTERNAL)
        ));
        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        when(users.findById(9L)).thenReturn(Optional.of(user(
            9L,
            "ACTIVE",
            UserAccountType.COMPANY,
            2L
        )));
        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        verify(sessions, never()).touch(any(), any());
    }

    @Test
    void requireLobbyUserRejectsAnOtherwiseMatchingBlankWebSessionId() {
        LobbySession lobbySession = new LobbySession(
            31L,
            9L,
            " ",
            1L,
            LobbySession.COLLAB_AUDIENCE,
            NOW.plusSeconds(3600),
            null
        );
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW))
            .thenReturn(Optional.of(lobbySession));
        when(webSessions.findActive(" ")).thenReturn(Optional.of(new WebSession(
            " ",
            9L,
            1L,
            null,
            WebSession.ACTIVE,
            NOW.plusSeconds(3600)
        )));
        when(users.findById(9L)).thenReturn(Optional.of(
            user(9L, "ACTIVE", UserAccountType.COMPANY)
        ));
        when(sessions.touch(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(true);

        captureInvalidSession(() -> service.requireLobbyUser(RAW_TOKEN));

        verify(sessions, never()).touch(any(), any());
    }

    @Test
    void logoutRevokesOnlyTheRootLobbyAndWorkspaceSessionsForTheCurrentWebSession() {
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW))
            .thenReturn(Optional.of(boundLobbySession()));
        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(activeRootSession()));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COMPANY)));
        when(sessions.touch(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
            new MockHttpServletRequest("POST", "/api/collaboration/auth/logout"),
            response
        ));

        service.logout(RAW_TOKEN, "csrf-logout-a");
        service.logout(null, null);

        verify(csrfNonces).validateAndTouch("web-session-a", 9L, 1L, "csrf-logout-a");
        verify(webSessions).revokeCurrent("web-session-a", 9L, NOW, "USER_LOGOUT");
        verify(sessions).revokeActiveForWebSession("web-session-a", NOW);
        verify(workspaceSessions).revokeActiveForWebSession("web-session-a", NOW);
        verify(csrfNonces).revokeBySessionId("web-session-a");
        verify(webSessions, never()).extendIfActive(anyString(), any(), any(), any(), any());
        verify(sessions, never()).touchAndExtend(any(), any(), any());
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        verify(workspaceSessions, never()).revokeActiveForWebSession("web-session-b", NOW);
        verify(workspaceSessions, never()).revokeActiveForUser(9L, NOW);
        verify(sessions, never()).revoke(any(), any());
    }

    @Test
    void invalidCsrfCannotLogoutOrRevokeTheRootSession() {
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW))
            .thenReturn(Optional.of(boundLobbySession()));
        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(activeRootSession()));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COMPANY)));
        when(sessions.touch(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(true);
        doThrow(new BusinessException(
            "COLLABORATION_CSRF_INVALID",
            "CSRF 校验失败",
            HttpStatus.FORBIDDEN
        )).when(csrfNonces).validateAndTouch("web-session-a", 9L, 1L, "wrong-csrf");

        assertThatThrownBy(() -> service.logout(RAW_TOKEN, "wrong-csrf"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_CSRF_INVALID");

        verify(webSessions, never()).revokeCurrent(anyString(), any(), any(), anyString());
        verify(sessions, never()).revokeActiveForWebSession(anyString(), any());
        verify(workspaceSessions, never()).revokeActiveForWebSession(anyString(), any());
    }

    @Test
    void csrfRejectionOnUnsafeRequestNeverEmitsRefreshedLobbyCookie() {
        Instant targetExpiry = NOW.plus(SEVEN_DAYS);
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW))
            .thenReturn(Optional.of(boundLobbySession()));
        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(activeRootSession()));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COMPANY)));
        when(webSessions.extendIfActive("web-session-a", 9L, 1L, targetExpiry, NOW)).thenReturn(true);
        when(sessions.touchAndExtend(new TokenDigest(TOKEN_DIGEST), NOW, targetExpiry)).thenReturn(true);
        doThrow(new BusinessException(
            "COLLABORATION_CSRF_INVALID",
            "CSRF 校验失败",
            HttpStatus.FORBIDDEN
        )).when(csrfNonces).validateAndTouch("web-session-a", 9L, 1L, "wrong-csrf");
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
            new MockHttpServletRequest("POST", "/api/collaboration/projects/503:enter"),
            response
        ));

        assertThatThrownBy(() -> service.requireLobbyUserAndCsrf(RAW_TOKEN, "wrong-csrf"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_CSRF_INVALID");

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    @Test
    void csrfBootstrapRequiresTheLiveLobbyAndIssuesForItsExactRootBinding() {
        LobbySession lobbySession = new LobbySession(
            31L,
            9L,
            "web-session-a",
            1L,
            LobbySession.COLLAB_AUDIENCE,
            FRESH_EXPIRES_AT,
            null
        );
        when(sessions.findActive(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(Optional.of(lobbySession));
        when(webSessions.findActive("web-session-a")).thenReturn(Optional.of(new WebSession(
            "web-session-a", 9L, 1L, null, WebSession.ACTIVE, FRESH_EXPIRES_AT
        )));
        when(users.findById(9L)).thenReturn(Optional.of(user(9L, "ACTIVE", UserAccountType.COMPANY)));
        when(sessions.touch(new TokenDigest(TOKEN_DIGEST), NOW)).thenReturn(true);
        when(csrfNonces.issue("web-session-a", 9L, 1L))
            .thenReturn(new IssuedCsrfNonce("csrf-tab-b", NOW.plusSeconds(600)));

        var response = service.bootstrapCsrf(RAW_TOKEN);

        assertThat(response).isEqualTo(new CollaborationWebAuthDtos.CsrfTokenResponse(
            "csrf-tab-b",
            NOW.plusSeconds(600)
        ));
        verify(csrfNonces).issue("web-session-a", 9L, 1L);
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
        return user(id, status, accountType, 1L);
    }

    private UserAccount user(
        Long id,
        String status,
        UserAccountType accountType,
        Long authVersion
    ) {
        return new UserAccount(
            id,
            "member-" + id,
            "stored-password-hash-" + id,
            "项目成员",
            status,
            accountType,
            "13800138000",
            null,
            null,
            authVersion
        );
    }

    private LobbySession boundLobbySession() {
        return new LobbySession(
            31L,
            9L,
            "web-session-a",
            1L,
            LobbySession.COLLAB_AUDIENCE,
            NOW.plusSeconds(3600),
            null
        );
    }

    private WebSession activeRootSession() {
        return new WebSession(
            "web-session-a",
            9L,
            1L,
            null,
            WebSession.ACTIVE,
            NOW.plusSeconds(3600)
        );
    }
}
