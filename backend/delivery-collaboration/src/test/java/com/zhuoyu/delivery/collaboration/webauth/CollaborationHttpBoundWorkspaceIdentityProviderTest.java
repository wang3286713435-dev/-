package com.zhuoyu.delivery.collaboration.webauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class CollaborationHttpBoundWorkspaceIdentityProviderTest {

    private final CollaborationWebAuthService webAuth = mock(CollaborationWebAuthService.class);
    private final CollaborationOriginGuard originGuard = mock(CollaborationOriginGuard.class);
    private final CollaborationProperties properties = new CollaborationProperties();
    private final CollaborationHttpBoundWorkspaceIdentityProvider provider =
        new CollaborationHttpBoundWorkspaceIdentityProvider(webAuth, originGuard, properties);

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void noHttpRequestDoesNotInventAnIdentity() {
        assertThat(provider.current()).isEmpty();

        verifyNoInteractions(webAuth, originGuard);
    }

    @Test
    void defaultConfigurationRequiresTheHttpOnlyCookie() {
        bind(new MockHttpServletRequest("GET", "/api/collaboration/projects/503/members"));

        assertThatThrownBy(provider::current)
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_EXPIRED");

        verifyNoInteractions(webAuth, originGuard);
    }

    @Test
    void explicitlyEnabledLegacyHeaderMayFallBackToTheCallerToken() {
        properties.setLegacyWorkspaceHeaderEnabled(true);
        bind(new MockHttpServletRequest("GET", "/api/collaboration/projects/503/members"));

        assertThat(provider.current()).isEmpty();

        verifyNoInteractions(webAuth, originGuard);
    }

    @Test
    void readRequestResolvesTheHttpOnlyLobbyCookieOncePerRequest() {
        MockHttpServletRequest request = request("GET", "/api/collaboration/projects/503/members");
        var lobbyUser = lobbyUser();
        when(webAuth.requireLobbyUser("lobby-cookie")).thenReturn(lobbyUser);
        bind(request);

        assertThat(provider.current()).contains(identity());
        assertThat(provider.current()).contains(identity());

        verify(webAuth).requireLobbyUser("lobby-cookie");
        verify(webAuth, never()).requireLobbyUserAndCsrf(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
        verifyNoInteractions(originGuard);
    }

    @Test
    void unsafeRequestChecksExactOriginAndCsrfBeforeExposingIdentity() {
        MockHttpServletRequest request = request("POST", "/api/collaboration/projects/503/messages");
        request.addHeader(HttpHeaders.ORIGIN, "https://collab.zhuoyusmart.top");
        request.addHeader(CollaborationWebAuthController.CSRF_HEADER, "csrf-nonce");
        when(webAuth.requireLobbyUserAndCsrf("lobby-cookie", "csrf-nonce"))
            .thenReturn(lobbyUser());
        bind(request);

        assertThat(provider.current()).contains(identity());

        var order = inOrder(originGuard, webAuth);
        order.verify(originGuard).requireExact("https://collab.zhuoyusmart.top");
        order.verify(webAuth).requireLobbyUserAndCsrf("lobby-cookie", "csrf-nonce");
    }

    @Test
    void invalidOriginStopsBeforeCookieOrCsrfValidation() {
        MockHttpServletRequest request = request("DELETE", "/api/collaboration/projects/503/messages/9");
        request.addHeader(HttpHeaders.ORIGIN, "https://evil.example");
        request.addHeader(CollaborationWebAuthController.CSRF_HEADER, "csrf-nonce");
        org.mockito.Mockito.doThrow(new BusinessException(
            "COLLABORATION_ORIGIN_INVALID",
            "请求来源无效",
            HttpStatus.FORBIDDEN
        )).when(originGuard).requireExact("https://evil.example");
        bind(request);

        assertThatThrownBy(provider::current)
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_ORIGIN_INVALID");

        verifyNoInteractions(webAuth);
    }

    @Test
    void anUnknownHttpMethodIsTreatedAsUnsafeByDefault() {
        MockHttpServletRequest request = request("PURGE", "/api/collaboration/projects/503/cache");
        request.addHeader(HttpHeaders.ORIGIN, "https://collab.zhuoyusmart.top");
        request.addHeader(CollaborationWebAuthController.CSRF_HEADER, "csrf-nonce");
        when(webAuth.requireLobbyUserAndCsrf("lobby-cookie", "csrf-nonce"))
            .thenReturn(lobbyUser());
        bind(request);

        assertThat(provider.current()).contains(identity());

        verify(originGuard).requireExact("https://collab.zhuoyusmart.top");
        verify(webAuth).requireLobbyUserAndCsrf("lobby-cookie", "csrf-nonce");
    }

    private MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setCookies(new Cookie(
            CollaborationWebAuthController.LOBBY_COOKIE,
            "lobby-cookie"
        ));
        return request;
    }

    private void bind(MockHttpServletRequest request) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private CollaborationWebAuthDtos.LobbyUser lobbyUser() {
        return new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            "sid-browser-a",
            4L,
            Instant.parse("2026-07-28T15:00:00Z")
        );
    }

    private com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider.Identity identity() {
        return new com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider.Identity(
            "sid-browser-a",
            7L,
            4L,
            Instant.parse("2026-07-28T15:00:00Z")
        );
    }
}
