package com.zhuoyu.delivery.core.auth.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.auth.domain.TokenClaims;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.dto.LoginRequest;
import com.zhuoyu.delivery.core.auth.dto.RefreshTokenRequest;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.config.JwtProperties;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.core.context.SecurityContextHolder;

class WebSessionLoginApplicationServiceTest {

    @Test
    void loginCreatesOneWebSessionAndIssuesBothTokensForItsSid() throws Exception {
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        WebSessionStore webSessions = mock(WebSessionStore.class);
        JwtTokenProvider tokens = new JwtTokenProvider(jwtProperties());
        UserAccount user = new UserAccount(
            9L,
            "employee",
            "stored-password-hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            "13800138000",
            "项目部",
            null,
            7L
        );
        when(users.findByUsernameOrPhoneNumber("employee")).thenReturn(Optional.of(user));
        when(users.findByIdForUpdate(user.id())).thenReturn(Optional.of(user));
        when(passwords.matches("secret", user.passwordHash())).thenReturn(true);
        when(projects.listAccessibleProjects(user.id())).thenReturn(List.of(
            new AccessibleProject(21L, "P-21", "测试项目", null, "ACTIVE", null, "MEMBER", "成员")
        ));
        AuthApplicationService service = new AuthApplicationService(
            users,
            projects,
            tokens,
            passwords,
            mock(AuditLogApplicationService.class),
            webSessions
        );

        var response = service.login(new LoginRequest("employee", "secret"));

        TokenClaims access = tokens.parseAccessToken(response.accessToken());
        TokenClaims refresh = tokens.parseRefreshToken(response.refreshToken());
        assertThat(access.sessionId()).isNotBlank();
        assertThat(refresh.sessionId()).isEqualTo(access.sessionId());

        ArgumentCaptor<WebSession> created = ArgumentCaptor.forClass(WebSession.class);
        verify(webSessions).create(created.capture());
        assertThat(created.getValue()).satisfies(session -> {
            assertThat(session.sessionId()).isEqualTo(access.sessionId());
            assertThat(session.userId()).isEqualTo(user.id());
            assertThat(session.accountAuthVersion()).isEqualTo(user.authVersion());
            assertThat(session.status()).isEqualTo(WebSession.ACTIVE);
            assertThat(session.refreshTokenHash()).isEqualTo(sha256Base64Url(response.refreshToken()));
            assertThat(session.refreshTokenHash()).isNotEqualTo(response.refreshToken());
        });
        var lockOrder = inOrder(users, webSessions);
        lockOrder.verify(users).findByIdForUpdate(user.id());
        lockOrder.verify(webSessions).create(created.getValue());
    }

    @Test
    void refreshRotatesTheStoredDigestForTheSameSidAndRejectsReplay() throws Exception {
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        InMemoryWebSessionStore webSessions = new InMemoryWebSessionStore();
        JwtTokenProvider tokens = new JwtTokenProvider(jwtProperties());
        UserAccount user = new UserAccount(
            9L,
            "employee",
            "stored-password-hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            "13800138000",
            "项目部",
            null,
            7L
        );
        when(users.findByUsernameOrPhoneNumber("employee")).thenReturn(Optional.of(user));
        when(users.findByIdForUpdate(user.id())).thenReturn(Optional.of(user));
        when(users.findById(user.id())).thenReturn(Optional.of(user));
        when(passwords.matches("secret", user.passwordHash())).thenReturn(true);
        when(projects.listAccessibleProjects(user.id())).thenReturn(List.of(
            new AccessibleProject(21L, "P-21", "测试项目", null, "ACTIVE", null, "MEMBER", "成员")
        ));
        WebSession anotherDevice = new WebSession(
            "another-device-session-id",
            user.id(),
            user.authVersion(),
            "another-device-refresh-hash",
            WebSession.ACTIVE,
            Instant.now().plus(Duration.ofDays(7))
        );
        webSessions.seed(anotherDevice);
        AuthApplicationService service = new AuthApplicationService(
            users,
            projects,
            tokens,
            passwords,
            mock(AuditLogApplicationService.class),
            webSessions
        );
        var login = service.login(new LoginRequest("employee", "secret"));
        TokenClaims loginClaims = tokens.parseRefreshToken(login.refreshToken());

        var refreshed = service.refresh(new RefreshTokenRequest(login.refreshToken()));

        TokenClaims refreshedAccess = tokens.parseAccessToken(refreshed.accessToken());
        TokenClaims refreshedRefresh = tokens.parseRefreshToken(refreshed.refreshToken());
        assertThat(refreshedAccess.sessionId()).isEqualTo(loginClaims.sessionId());
        assertThat(refreshedRefresh.sessionId()).isEqualTo(loginClaims.sessionId());
        assertThat(refreshedAccess.authVersion()).isEqualTo(user.authVersion());
        assertThat(webSessions.session(loginClaims.sessionId()).refreshTokenHash())
            .isEqualTo(sha256Base64Url(refreshed.refreshToken()));
        assertThat(webSessions.session(anotherDevice.sessionId())).isEqualTo(anotherDevice);

        BusinessException replay = catchThrowableOfType(
            () -> service.refresh(new RefreshTokenRequest(login.refreshToken())),
            BusinessException.class
        );
        assertThat(replay.getCode()).isEqualTo("CORE_AUTH_INVALID_TOKEN");
        assertThat(replay.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);

        webSessions.failNextRotation();
        BusinessException casFailure = catchThrowableOfType(
            () -> service.refresh(new RefreshTokenRequest(refreshed.refreshToken())),
            BusinessException.class
        );
        assertThat(casFailure.getCode()).isEqualTo(replay.getCode());
        assertThat(casFailure.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(webSessions.rotationAttempts()).isEqualTo(2);
        assertThat(webSessions.session(anotherDevice.sessionId())).isEqualTo(anotherDevice);
    }

    @Test
    void logoutRevokesOnlyTheCurrentSidForAccessAndRefreshTokens() throws Exception {
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        InMemoryWebSessionStore webSessions = new InMemoryWebSessionStore();
        JwtTokenProvider tokens = new JwtTokenProvider(jwtProperties());
        UserAccount user = new UserAccount(
            9L,
            "employee",
            "stored-password-hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            "13800138000",
            "项目部",
            null,
            7L
        );
        when(users.findByUsernameOrPhoneNumber("employee")).thenReturn(Optional.of(user));
        when(users.findByIdForUpdate(user.id())).thenReturn(Optional.of(user));
        when(users.findById(user.id())).thenReturn(Optional.of(user));
        when(passwords.matches("secret", user.passwordHash())).thenReturn(true);
        when(projects.listAccessibleProjects(user.id())).thenReturn(List.of(
            new AccessibleProject(21L, "P-21", "测试项目", null, "ACTIVE", null, "MEMBER", "成员")
        ));
        AuthApplicationService service = new AuthApplicationService(
            users,
            projects,
            tokens,
            passwords,
            mock(AuditLogApplicationService.class),
            webSessions
        );
        JwtAuthenticationFilter accessFilter = new JwtAuthenticationFilter(
            tokens,
            webSessions,
            users
        );
        var terminalA = service.login(new LoginRequest("employee", "secret"));
        var terminalB = service.login(new LoginRequest("employee", "secret"));
        TokenClaims terminalAClaims = tokens.parseAccessToken(terminalA.accessToken());
        TokenClaims terminalBClaims = tokens.parseAccessToken(terminalB.accessToken());

        assertThat(accessTokenPrincipal(accessFilter, terminalA.accessToken()))
            .extracting(AuthenticatedPrincipal::sessionId)
            .isEqualTo(terminalAClaims.sessionId());
        assertThat(accessTokenPrincipal(accessFilter, terminalB.accessToken()))
            .extracting(AuthenticatedPrincipal::sessionId)
            .isEqualTo(terminalBClaims.sessionId());

        service.logout(user.id(), terminalA.currentProjectId(), terminalAClaims.sessionId());

        assertThat(accessTokenPrincipal(accessFilter, terminalA.accessToken())).isNull();
        assertThat(accessTokenPrincipal(accessFilter, terminalB.accessToken()))
            .extracting(AuthenticatedPrincipal::sessionId)
            .isEqualTo(terminalBClaims.sessionId());
        BusinessException terminalARefresh = catchThrowableOfType(
            () -> service.refresh(new RefreshTokenRequest(terminalA.refreshToken())),
            BusinessException.class
        );
        assertThat(terminalARefresh.getCode()).isEqualTo("CORE_AUTH_INVALID_TOKEN");
        assertThat(terminalARefresh.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(service.refresh(new RefreshTokenRequest(terminalB.refreshToken())).accessToken())
            .isNotBlank();
        assertThat(webSessions.findActive(terminalAClaims.sessionId())).isEmpty();
        assertThat(webSessions.findActive(terminalBClaims.sessionId())).isPresent();
    }

    @Test
    void projectSwitchKeepsTheCurrentSidAndRotatesOnlyItsRefreshToken() throws Exception {
        UserAccountRepository users = mock(UserAccountRepository.class);
        ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        InMemoryWebSessionStore webSessions = new InMemoryWebSessionStore();
        JwtTokenProvider tokens = new JwtTokenProvider(jwtProperties());
        UserAccount user = new UserAccount(
            9L,
            "employee",
            "stored-password-hash",
            "员工",
            "ACTIVE",
            UserAccountType.COMPANY,
            "13800138000",
            "项目部",
            null,
            7L
        );
        AccessibleProject initialProject = new AccessibleProject(
            21L, "P-21", "初始项目", null, "ACTIVE", null, "MEMBER", "成员"
        );
        AccessibleProject targetProject = new AccessibleProject(
            22L, "P-22", "目标项目", null, "ACTIVE", null, "MEMBER", "成员"
        );
        when(users.findByUsernameOrPhoneNumber("employee")).thenReturn(Optional.of(user));
        when(users.findByIdForUpdate(user.id())).thenReturn(Optional.of(user));
        when(users.findById(user.id())).thenReturn(Optional.of(user));
        when(passwords.matches("secret", user.passwordHash())).thenReturn(true);
        when(projects.listAccessibleProjects(user.id())).thenReturn(List.of(
            initialProject,
            targetProject
        ));
        when(projects.requireAccessibleProject(user.id(), targetProject.id()))
            .thenReturn(targetProject);
        AuthApplicationService service = new AuthApplicationService(
            users,
            projects,
            tokens,
            passwords,
            mock(AuditLogApplicationService.class),
            webSessions
        );
        JwtAuthenticationFilter accessFilter = new JwtAuthenticationFilter(
            tokens,
            webSessions,
            users
        );
        var terminalA = service.login(new LoginRequest("employee", "secret"));
        var terminalB = service.login(new LoginRequest("employee", "secret"));
        TokenClaims terminalAClaims = tokens.parseAccessToken(terminalA.accessToken());
        TokenClaims terminalBClaims = tokens.parseAccessToken(terminalB.accessToken());
        WebSession terminalBBeforeSwitch = webSessions.session(terminalBClaims.sessionId());
        AuthenticatedPrincipal terminalAPrincipal = new AuthenticatedPrincipal(
            user.id(),
            user.username(),
            initialProject.id(),
            user.authVersion(),
            terminalAClaims.sessionId()
        );

        BusinessException missingRefresh = catchThrowableOfType(
            () -> service.switchProject(terminalAPrincipal, targetProject.id(), null),
            BusinessException.class
        );
        assertThat(missingRefresh.getCode()).isEqualTo("CORE_AUTH_INVALID_TOKEN");
        assertThat(missingRefresh.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        BusinessException anotherTerminalRefresh = catchThrowableOfType(
            () -> service.switchProject(
                terminalAPrincipal,
                targetProject.id(),
                terminalB.refreshToken()
            ),
            BusinessException.class
        );
        assertThat(anotherTerminalRefresh.getCode()).isEqualTo("CORE_AUTH_INVALID_TOKEN");
        assertThat(anotherTerminalRefresh.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var switched = service.switchProject(
            terminalAPrincipal,
            targetProject.id(),
            terminalA.refreshToken()
        );

        TokenClaims switchedAccess = tokens.parseAccessToken(switched.accessToken());
        TokenClaims switchedRefresh = tokens.parseRefreshToken(switched.refreshToken());
        assertThat(switchedAccess.sessionId()).isEqualTo(terminalAClaims.sessionId());
        assertThat(switchedRefresh.sessionId()).isEqualTo(terminalAClaims.sessionId());
        assertThat(switchedAccess.currentProjectId()).isEqualTo(targetProject.id());
        assertThat(accessTokenPrincipal(accessFilter, switched.accessToken()))
            .extracting(AuthenticatedPrincipal::sessionId)
            .isEqualTo(terminalAClaims.sessionId());
        assertThat(webSessions.session(terminalBClaims.sessionId()))
            .isEqualTo(terminalBBeforeSwitch);
        BusinessException oldRefresh = catchThrowableOfType(
            () -> service.refresh(new RefreshTokenRequest(terminalA.refreshToken())),
            BusinessException.class
        );
        assertThat(oldRefresh.getCode()).isEqualTo("CORE_AUTH_INVALID_TOKEN");
        var refreshedTerminalA = service.refresh(new RefreshTokenRequest(switched.refreshToken()));
        assertThat(refreshedTerminalA.accessToken()).isNotBlank();
        assertThat(service.refresh(new RefreshTokenRequest(terminalB.refreshToken())).accessToken())
            .isNotBlank();
        WebSession terminalBAfterRefresh = webSessions.session(terminalBClaims.sessionId());
        AuthenticatedPrincipal switchedPrincipal = new AuthenticatedPrincipal(
            user.id(),
            user.username(),
            targetProject.id(),
            user.authVersion(),
            terminalAClaims.sessionId()
        );

        webSessions.failNextRotation();
        BusinessException casFailure = catchThrowableOfType(
            () -> service.switchProject(
                switchedPrincipal,
                targetProject.id(),
                refreshedTerminalA.refreshToken()
            ),
            BusinessException.class
        );
        assertThat(casFailure.getCode()).isEqualTo("CORE_AUTH_INVALID_TOKEN");
        assertThat(casFailure.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(webSessions.session(terminalBClaims.sessionId()))
            .isEqualTo(terminalBAfterRefresh);
    }

    private AuthenticatedPrincipal accessTokenPrincipal(
        JwtAuthenticationFilter filter,
        String accessToken
    ) throws Exception {
        SecurityContextHolder.clearContext();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        Object principal = SecurityContextHolder.getContext().getAuthentication() == null
            ? null
            : SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        SecurityContextHolder.clearContext();
        return principal instanceof AuthenticatedPrincipal authenticatedPrincipal
            ? authenticatedPrincipal
            : null;
    }

    private JwtProperties jwtProperties() {
        JwtProperties properties = new JwtProperties();
        properties.setIssuer("zhuoyu-test");
        properties.setSecret("0123456789abcdef0123456789abcdef0123456789abcdef");
        properties.setAccessTokenTtl(Duration.ofMinutes(15));
        properties.setRefreshTokenTtl(Duration.ofDays(7));
        return properties;
    }

    private String sha256Base64Url(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
            .digest(value.getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static final class InMemoryWebSessionStore implements WebSessionStore {

        private final Map<String, WebSession> sessions = new LinkedHashMap<>();
        private boolean failNextRotation;
        private int rotationAttempts;

        @Override
        public void create(WebSession session) {
            sessions.put(session.sessionId(), session);
        }

        @Override
        public Optional<WebSession> findActive(String sessionId) {
            return Optional.ofNullable(sessions.get(sessionId))
                .filter(session -> WebSession.ACTIVE.equals(session.status()));
        }

        @Override
        public boolean claimIfActive(
            String sessionId,
            Long userId,
            Long accountAuthVersion,
            Instant now
        ) {
            WebSession current = sessions.get(sessionId);
            return current != null
                && current.userId().equals(userId)
                && current.accountAuthVersion().equals(accountAuthVersion)
                && WebSession.ACTIVE.equals(current.status())
                && current.expiresAt().isAfter(now);
        }

        @Override
        public boolean rotateRefreshToken(
            String sessionId,
            String expectedRefreshTokenHash,
            String replacementRefreshTokenHash,
            Instant replacementExpiresAt,
            Instant now
        ) {
            rotationAttempts++;
            if (failNextRotation) {
                failNextRotation = false;
                return false;
            }
            WebSession current = sessions.get(sessionId);
            if (
                current == null
                || !WebSession.ACTIVE.equals(current.status())
                || !current.expiresAt().isAfter(now)
                || !current.refreshTokenHash().equals(expectedRefreshTokenHash)
            ) {
                return false;
            }
            sessions.put(sessionId, new WebSession(
                current.sessionId(),
                current.userId(),
                current.accountAuthVersion(),
                replacementRefreshTokenHash,
                current.status(),
                replacementExpiresAt
            ));
            return true;
        }

        @Override
        public boolean revokeCurrent(
            String sessionId,
            Long userId,
            Instant now,
            String reason
        ) {
            WebSession current = sessions.get(sessionId);
            if (
                current == null
                || !current.userId().equals(userId)
                || !WebSession.ACTIVE.equals(current.status())
            ) {
                return false;
            }
            sessions.put(sessionId, new WebSession(
                current.sessionId(),
                current.userId(),
                current.accountAuthVersion(),
                null,
                "REVOKED",
                current.expiresAt()
            ));
            return true;
        }

        void seed(WebSession session) {
            sessions.put(session.sessionId(), session);
        }

        WebSession session(String sessionId) {
            return sessions.get(sessionId);
        }

        void failNextRotation() {
            failNextRotation = true;
        }

        int rotationAttempts() {
            return rotationAttempts;
        }
    }
}
