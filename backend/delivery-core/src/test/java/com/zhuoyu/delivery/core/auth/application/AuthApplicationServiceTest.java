package com.zhuoyu.delivery.core.auth.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.auth.domain.TokenClaims;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.dto.LoginRequest;
import com.zhuoyu.delivery.core.auth.dto.RefreshTokenRequest;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthApplicationServiceTest {

    private UserAccountRepository userAccounts;
    private ProjectAccessApplicationService projectAccess;
    private JwtTokenProvider jwtTokens;
    private PasswordEncoder passwords;
    private WebSessionStore webSessions;
    private AuthApplicationService service;

    @BeforeEach
    void setUp() {
        userAccounts = mock(UserAccountRepository.class);
        projectAccess = mock(ProjectAccessApplicationService.class);
        jwtTokens = mock(JwtTokenProvider.class);
        passwords = mock(PasswordEncoder.class);
        webSessions = mock(WebSessionStore.class);
        service = new AuthApplicationService(
            userAccounts,
            projectAccess,
            jwtTokens,
            passwords,
            mock(AuditLogApplicationService.class),
            webSessions
        );
    }

    @Test
    void dataHubLoginRejectsCollaborationExternalAccount() {
        UserAccount external = externalAccount();
        when(userAccounts.findByUsernameOrPhoneNumber("visitor")).thenReturn(Optional.of(external));
        when(passwords.matches("secret", external.passwordHash())).thenReturn(true);

        BusinessException exception = catchThrowableOfType(
            () -> service.login(new LoginRequest("visitor", "secret")),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("CORE_AUTH_ACCOUNT_TYPE_FORBIDDEN");
        assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(jwtTokens, never()).issueTokens(external.id(), external.username(), null);
    }

    @Test
    void dataHubLoginDoesNotRevealExternalAccountTypeBeforePasswordMatches() {
        UserAccount external = externalAccount();
        when(userAccounts.findByUsernameOrPhoneNumber("visitor")).thenReturn(Optional.of(external));
        when(passwords.matches("wrong", external.passwordHash())).thenReturn(false);

        BusinessException exception = catchThrowableOfType(
            () -> service.login(new LoginRequest("visitor", "wrong")),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("CORE_AUTH_INVALID_CREDENTIAL");
        assertThat(exception.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(jwtTokens, never()).issueTokens(external.id(), external.username(), null);
    }

    @Test
    void refreshRejectsOldTokenAfterAccountBecomesCollaborationExternal() {
        UserAccount external = externalAccount();
        String sessionId = "external-account-session";
        when(jwtTokens.parseRefreshToken("old-refresh"))
            .thenReturn(new TokenClaims(
                external.id(),
                external.username(),
                21L,
                external.authVersion(),
                sessionId,
                "REFRESH"
            ));
        when(webSessions.findActive(sessionId)).thenReturn(Optional.of(new WebSession(
            sessionId,
            external.id(),
            external.authVersion(),
            WebSessionSecrets.sha256Base64Url("old-refresh"),
            WebSession.ACTIVE,
            Instant.now().plusSeconds(60)
        )));
        when(userAccounts.findById(external.id())).thenReturn(Optional.of(external));

        BusinessException exception = catchThrowableOfType(
            () -> service.refresh(new RefreshTokenRequest("old-refresh")),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("CORE_AUTH_ACCOUNT_TYPE_FORBIDDEN");
        assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(jwtTokens, never()).issueTokens(external.id(), external.username(), 21L);
    }

    @Test
    void projectSwitchRejectsCollaborationExternalAccount() {
        UserAccount external = externalAccount();
        when(userAccounts.findById(external.id())).thenReturn(Optional.of(external));
        when(projectAccess.requireAccessibleProject(external.id(), 21L)).thenReturn(
            new AccessibleProject(21L, "P-21", "测试项目", null, "ACTIVE", null, "PROJECT_VIEWER", "只读")
        );

        BusinessException exception = catchThrowableOfType(
            () -> service.switchProject(
                new AuthenticatedPrincipal(
                    external.id(),
                    external.username(),
                    20L,
                    external.authVersion(),
                    "external-session"
                ),
                21L,
                "external-refresh"
            ),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("CORE_AUTH_ACCOUNT_TYPE_FORBIDDEN");
        assertThat(exception.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(projectAccess, never()).requireAccessibleProject(external.id(), 21L);
    }

    private UserAccount externalAccount() {
        return new UserAccount(
            9L,
            "visitor",
            "hash",
            "外部参与方",
            "ACTIVE",
            UserAccountType.COLLAB_EXTERNAL,
            "13800138000",
            "外部单位",
            null
        );
    }
}
