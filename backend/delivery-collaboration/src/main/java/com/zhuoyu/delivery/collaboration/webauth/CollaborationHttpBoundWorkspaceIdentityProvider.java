package com.zhuoyu.delivery.collaboration.webauth;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.WebUtils;

@Component
public final class CollaborationHttpBoundWorkspaceIdentityProvider
    implements BoundWorkspaceIdentityProvider {

    private static final String CACHE_ATTRIBUTE =
        CollaborationHttpBoundWorkspaceIdentityProvider.class.getName() + ".identity";

    private final CollaborationWebAuthService webAuth;
    private final CollaborationOriginGuard originGuard;
    private final CollaborationProperties properties;

    public CollaborationHttpBoundWorkspaceIdentityProvider(
        CollaborationWebAuthService webAuth,
        CollaborationOriginGuard originGuard,
        CollaborationProperties properties
    ) {
        this.webAuth = webAuth;
        this.originGuard = originGuard;
        this.properties = properties;
    }

    @Override
    public Optional<Identity> current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return Optional.empty();
        }
        HttpServletRequest request = attributes.getRequest();
        Object cached = request.getAttribute(CACHE_ATTRIBUTE);
        if (cached instanceof Identity identity) {
            return Optional.of(identity);
        }
        var cookie = WebUtils.getCookie(
            request,
            CollaborationWebAuthController.LOBBY_COOKIE
        );
        if (cookie == null || cookie.getValue() == null || cookie.getValue().isBlank()) {
            if (!properties.isLegacyWorkspaceHeaderEnabled()) {
                throw new BusinessException(
                    "COLLAB_SESSION_EXPIRED",
                    "工作区会话不存在或已过期，请重新进入项目",
                    HttpStatus.UNAUTHORIZED
                );
            }
            return Optional.empty();
        }

        CollaborationWebAuthDtos.LobbyUser lobbyUser;
        if (!isSafe(request.getMethod())) {
            originGuard.requireExact(request.getHeader(HttpHeaders.ORIGIN));
            lobbyUser = webAuth.requireLobbyUserAndCsrf(
                cookie.getValue(),
                request.getHeader(CollaborationWebAuthController.CSRF_HEADER)
            );
        } else {
            lobbyUser = webAuth.requireLobbyUser(cookie.getValue());
        }
        Identity identity = new Identity(
            lobbyUser.webSessionId(),
            lobbyUser.userId(),
            lobbyUser.accountAuthVersion(),
            lobbyUser.expiresAt()
        );
        request.setAttribute(CACHE_ATTRIBUTE, identity);
        return Optional.of(identity);
    }

    private static boolean isSafe(String method) {
        if (method == null) {
            return false;
        }
        return switch (method.toUpperCase(Locale.ROOT)) {
            case "GET", "HEAD", "OPTIONS" -> true;
            default -> false;
        };
    }
}
