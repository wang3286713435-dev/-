package com.zhuoyu.delivery.core.auth.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.config.JwtProperties;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class JwtAuthenticationFilterAccountStateTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void disabledAccountDoesNotEstablishAuthentication() throws Exception {
        JwtTokenProvider tokens = new JwtTokenProvider(jwtProperties());
        WebSessionStore sessions = mock(WebSessionStore.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        String sessionId = WebSessionSecrets.newSessionId();
        UserAccount disabled = account("DISABLED", 7L, UserAccountType.COMPANY);
        var tokenPair = tokens.issueTokens(
            disabled.id(),
            disabled.username(),
            21L,
            disabled.authVersion(),
            sessionId
        );
        when(sessions.findActive(sessionId)).thenReturn(Optional.of(new WebSession(
            sessionId,
            disabled.id(),
            disabled.authVersion(),
            WebSessionSecrets.sha256Base64Url(tokenPair.refreshToken()),
            WebSession.ACTIVE,
            Instant.now().plus(Duration.ofDays(7))
        )));
        when(users.findById(disabled.id())).thenReturn(Optional.of(disabled));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(tokens, sessions, users);

        authenticate(filter, tokenPair.accessToken());

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void accountAuthVersionDriftDoesNotEstablishAuthentication() throws Exception {
        JwtTokenProvider tokens = new JwtTokenProvider(jwtProperties());
        WebSessionStore sessions = mock(WebSessionStore.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        String sessionId = WebSessionSecrets.newSessionId();
        UserAccount tokenAccount = account("ACTIVE", 7L, UserAccountType.COMPANY);
        UserAccount currentAccount = account("ACTIVE", 8L, UserAccountType.COMPANY);
        var tokenPair = tokens.issueTokens(
            tokenAccount.id(),
            tokenAccount.username(),
            21L,
            tokenAccount.authVersion(),
            sessionId
        );
        when(sessions.findActive(sessionId)).thenReturn(Optional.of(new WebSession(
            sessionId,
            tokenAccount.id(),
            tokenAccount.authVersion(),
            WebSessionSecrets.sha256Base64Url(tokenPair.refreshToken()),
            WebSession.ACTIVE,
            Instant.now().plus(Duration.ofDays(7))
        )));
        when(users.findById(tokenAccount.id())).thenReturn(Optional.of(currentAccount));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(tokens, sessions, users);

        authenticate(filter, tokenPair.accessToken());

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void collaborationExternalAccountDoesNotEstablishDataHubAuthentication() throws Exception {
        JwtTokenProvider tokens = new JwtTokenProvider(jwtProperties());
        WebSessionStore sessions = mock(WebSessionStore.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        String sessionId = WebSessionSecrets.newSessionId();
        UserAccount external = account("ACTIVE", 7L, UserAccountType.COLLAB_EXTERNAL);
        var tokenPair = tokens.issueTokens(
            external.id(),
            external.username(),
            21L,
            external.authVersion(),
            sessionId
        );
        when(sessions.findActive(sessionId)).thenReturn(Optional.of(new WebSession(
            sessionId,
            external.id(),
            external.authVersion(),
            WebSessionSecrets.sha256Base64Url(tokenPair.refreshToken()),
            WebSession.ACTIVE,
            Instant.now().plus(Duration.ofDays(7))
        )));
        when(users.findById(external.id())).thenReturn(Optional.of(external));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(tokens, sessions, users);

        authenticate(filter, tokenPair.accessToken());

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private void authenticate(JwtAuthenticationFilter filter, String accessToken) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    }

    private UserAccount account(String status, Long authVersion, UserAccountType accountType) {
        return new UserAccount(
            9L,
            "employee",
            "stored-password-hash",
            "员工",
            status,
            accountType,
            "13800138000",
            "项目部",
            null,
            authVersion
        );
    }

    private JwtProperties jwtProperties() {
        JwtProperties properties = new JwtProperties();
        properties.setIssuer("zhuoyu-test");
        properties.setSecret("0123456789abcdef0123456789abcdef0123456789abcdef");
        properties.setAccessTokenTtl(Duration.ofMinutes(15));
        properties.setRefreshTokenTtl(Duration.ofDays(7));
        return properties;
    }
}
