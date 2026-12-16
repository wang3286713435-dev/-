package com.zhuoyu.delivery.collaboration.webauth;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.security.csrf.CsrfNonceService;
import com.zhuoyu.delivery.collaboration.session.domain.LobbySession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLobbySessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public class CollaborationWebAuthService {

    static final Duration LOBBY_SESSION_TTL = Duration.ofDays(7);
    static final Duration LOBBY_SLIDE_INTERVAL = Duration.ofHours(1);
    private static final String COOKIE_REFRESHED_ATTRIBUTE =
        CollaborationWebAuthService.class.getName() + ".cookieRefreshed";

    private final UserAccountRepository users;
    private final JdbcLobbySessionRepository sessions;
    private final JdbcWorkspaceSessionRepository workspaceSessions;
    private final WebSessionStore webSessions;
    private final CsrfNonceService csrfNonces;
    private final PasswordEncoder passwordEncoder;
    private final CollaborationTokenCodec tokenCodec;
    private final PhoneNumberNormalizer phoneNumberNormalizer;
    private final CollaborationProperties properties;
    private final Clock clock;
    private final String dummyPasswordHash;

    public CollaborationWebAuthService(
        UserAccountRepository users,
        JdbcLobbySessionRepository sessions,
        JdbcWorkspaceSessionRepository workspaceSessions,
        WebSessionStore webSessions,
        CsrfNonceService csrfNonces,
        PasswordEncoder passwordEncoder,
        CollaborationTokenCodec tokenCodec,
        PhoneNumberNormalizer phoneNumberNormalizer,
        Clock clock
    ) {
        this(
            users,
            sessions,
            workspaceSessions,
            webSessions,
            csrfNonces,
            passwordEncoder,
            tokenCodec,
            phoneNumberNormalizer,
            new CollaborationProperties(),
            clock
        );
    }

    @Autowired
    public CollaborationWebAuthService(
        UserAccountRepository users,
        JdbcLobbySessionRepository sessions,
        JdbcWorkspaceSessionRepository workspaceSessions,
        WebSessionStore webSessions,
        CsrfNonceService csrfNonces,
        PasswordEncoder passwordEncoder,
        CollaborationTokenCodec tokenCodec,
        PhoneNumberNormalizer phoneNumberNormalizer,
        CollaborationProperties properties,
        Clock clock
    ) {
        this.users = users;
        this.sessions = sessions;
        this.workspaceSessions = workspaceSessions;
        this.webSessions = webSessions;
        this.csrfNonces = csrfNonces;
        this.passwordEncoder = passwordEncoder;
        this.tokenCodec = tokenCodec;
        this.phoneNumberNormalizer = phoneNumberNormalizer;
        this.properties = properties;
        this.clock = clock;
        // A missing account still performs one real password-hash comparison.
        // This prevents the fast failure path from revealing account existence.
        this.dummyPasswordHash = passwordEncoder.encode(tokenCodec.randomToken());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CollaborationWebAuthDtos.IssuedLobbySession passwordLogin(String loginName, String password) {
        String normalizedLoginName = loginName == null ? "" : loginName.trim();
        Optional<UserAccount> candidate = findLoginCandidate(normalizedLoginName);
        String passwordHash = candidate.map(UserAccount::passwordHash).orElse(dummyPasswordHash);
        boolean passwordMatches = matchesSafely(password, passwordHash);

        UserAccount authenticated = candidate.orElse(null);
        if (!passwordMatches || authenticated == null || !isActiveCompany(authenticated)) {
            throw invalidCredentials();
        }
        UserAccount user = users.findByIdForUpdate(authenticated.id())
            .filter(locked -> sameAuthenticatedAccount(authenticated, locked))
            .orElseThrow(CollaborationWebAuthService::invalidCredentials);

        Instant now = clock.instant();
        Instant expiresAt = now.plus(LOBBY_SESSION_TTL);
        String rawToken = tokenCodec.randomToken();
        TokenDigest tokenDigest = new TokenDigest(tokenCodec.sha256(rawToken));
        String webSessionId = WebSessionSecrets.newSessionId();
        webSessions.create(new WebSession(
            webSessionId,
            user.id(),
            user.authVersion(),
            null,
            WebSession.ACTIVE,
            expiresAt
        ));
        sessions.insert(new LobbySession.New(
            tokenDigest,
            user.id(),
            webSessionId,
            user.authVersion(),
            expiresAt
        ));
        var csrf = csrfNonces.issue(webSessionId, user.id(), user.authVersion());
        users.updateLastLoginAt(user.id());

        return new CollaborationWebAuthDtos.IssuedLobbySession(
            rawToken,
            new CollaborationWebAuthDtos.CollaborationLoginSession(
                user.id(),
                user.displayName(),
                user.accountType(),
                expiresAt,
                csrf.nonce(),
                csrf.expiresAt()
            ),
            LOBBY_SESSION_TTL
        );
    }

    public CollaborationWebAuthDtos.CsrfTokenResponse bootstrapCsrf(String rawCookie) {
        CollaborationWebAuthDtos.LobbyUser lobbyUser = requireLobbyUser(rawCookie);
        var csrf = csrfNonces.issue(
            lobbyUser.webSessionId(),
            lobbyUser.userId(),
            lobbyUser.accountAuthVersion()
        );
        return new CollaborationWebAuthDtos.CsrfTokenResponse(csrf.nonce(), csrf.expiresAt());
    }

    @Transactional(
        propagation = Propagation.REQUIRES_NEW,
        isolation = Isolation.READ_COMMITTED
    )
    public CollaborationWebAuthDtos.LobbyUser requireLobbyUserAndCsrf(
        String rawCookie,
        String rawCsrfToken
    ) {
        ResolvedLobbyUser resolved = requireLobbyUserInternal(rawCookie, true);
        csrfNonces.validateAndTouch(
            resolved.user().webSessionId(),
            resolved.user().userId(),
            resolved.user().accountAuthVersion(),
            rawCsrfToken
        );
        if (resolved.slid()) {
            refreshLobbyCookieIfPossible(rawCookie);
        }
        return resolved.user();
    }

    @Transactional(
        propagation = Propagation.REQUIRES_NEW,
        isolation = Isolation.READ_COMMITTED
    )
    public CollaborationWebAuthDtos.LobbyUser requireLobbyUser(String rawCookie) {
        ResolvedLobbyUser resolved = requireLobbyUserInternal(rawCookie, true);
        if (resolved.slid()) {
            refreshLobbyCookieIfPossible(rawCookie);
        }
        return resolved.user();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void logout(String rawCookie, String rawCsrfToken) {
        if (rawCookie == null || rawCookie.isBlank()) {
            return;
        }
        CollaborationWebAuthDtos.LobbyUser lobbyUser =
            requireLobbyUserInternal(rawCookie, false).user();
        csrfNonces.validateAndTouch(
            lobbyUser.webSessionId(),
            lobbyUser.userId(),
            lobbyUser.accountAuthVersion(),
            rawCsrfToken
        );
        Instant now = clock.instant();
        webSessions.revokeCurrent(
            lobbyUser.webSessionId(),
            lobbyUser.userId(),
            now,
            "USER_LOGOUT"
        );
        sessions.revokeActiveForWebSession(lobbyUser.webSessionId(), now);
        workspaceSessions.revokeActiveForWebSession(lobbyUser.webSessionId(), now);
        csrfNonces.revokeBySessionId(lobbyUser.webSessionId());
    }

    private ResolvedLobbyUser requireLobbyUserInternal(String rawCookie, boolean allowSliding) {
        if (rawCookie == null || rawCookie.isBlank()) {
            throw invalidLobbySession();
        }

        Instant now = clock.instant();
        TokenDigest tokenDigest = digest(rawCookie);
        LobbySession session = sessions.findActive(tokenDigest, now)
            .orElseThrow(CollaborationWebAuthService::invalidLobbySession);
        if (!webSessions.claimIfActive(
            session.webSessionId(),
            session.userId(),
            session.accountAuthVersion(),
            now
        )) {
            throw invalidLobbySession();
        }
        WebSession webSession = webSessions.findActive(session.webSessionId())
            .filter(candidate -> validRootSession(candidate, session, now))
            .orElseThrow(CollaborationWebAuthService::invalidLobbySession);
        UserAccount user = users.findById(session.userId())
            .filter(candidate -> validCompanyAccount(candidate, session, webSession))
            .orElseThrow(CollaborationWebAuthService::invalidLobbySession);

        Instant currentExpiresAt = session.expiresAt().isBefore(webSession.expiresAt())
            ? session.expiresAt()
            : webSession.expiresAt();
        Instant targetExpiresAt = now.plus(LOBBY_SESSION_TTL);
        boolean shouldSlide = allowSliding
            && currentExpiresAt.isBefore(targetExpiresAt.minus(LOBBY_SLIDE_INTERVAL));
        Instant effectiveExpiresAt;
        if (shouldSlide) {
            if (!webSessions.extendIfActive(
                session.webSessionId(),
                session.userId(),
                session.accountAuthVersion(),
                targetExpiresAt,
                now
            )) {
                throw invalidLobbySession();
            }
            if (!sessions.touchAndExtend(tokenDigest, now, targetExpiresAt)) {
                throw invalidLobbySession();
            }
            effectiveExpiresAt = targetExpiresAt;
        } else {
            // The conditional touch is also the final authorization gate. If a
            // concurrent logout/revocation won after findActive, it updates zero
            // rows and this request must not keep using the stale session.
            if (!sessions.touch(tokenDigest, now)) {
                throw invalidLobbySession();
            }
            effectiveExpiresAt = currentExpiresAt;
        }
        return new ResolvedLobbyUser(
            new CollaborationWebAuthDtos.LobbyUser(
                user.id(),
                user.accountType(),
                session.webSessionId(),
                session.accountAuthVersion(),
                effectiveExpiresAt
            ),
            shouldSlide
        );
    }

    private void refreshLobbyCookieIfPossible(String rawCookie) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return;
        }
        if (Boolean.TRUE.equals(attrs.getRequest().getAttribute(COOKIE_REFRESHED_ATTRIBUTE))) {
            return;
        }
        HttpServletResponse response = attrs.getResponse();
        if (response == null || response.isCommitted()) {
            return;
        }
        ResponseCookie cookie = ResponseCookie.from(CollaborationWebAuthController.LOBBY_COOKIE, rawCookie)
            .httpOnly(true)
            .secure(properties.isViewerCookieSecure())
            .sameSite("Lax")
            .path(CollaborationWebAuthController.COOKIE_PATH)
            .maxAge(LOBBY_SESSION_TTL)
            .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        attrs.getRequest().setAttribute(COOKIE_REFRESHED_ATTRIBUTE, Boolean.TRUE);
    }

    private record ResolvedLobbyUser(
        CollaborationWebAuthDtos.LobbyUser user,
        boolean slid
    ) {
    }

    private boolean matchesSafely(String password, String passwordHash) {
        try {
            return password != null && passwordEncoder.matches(password, passwordHash);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private Optional<UserAccount> findLoginCandidate(String loginName) {
        Optional<UserAccount> exact = users.findByUsernameOrPhoneNumber(loginName);
        if (exact.isPresent()) {
            return exact;
        }
        try {
            String normalizedPhone = phoneNumberNormalizer.normalizeCorePhone(loginName);
            Optional<UserAccount> normalized = normalizedPhone.equals(loginName)
                ? Optional.empty()
                : users.findByPhoneNumber(normalizedPhone);
            if (normalized.isPresent()) {
                return normalized;
            }
            if (normalizedPhone.startsWith("+86") && normalizedPhone.length() == 14) {
                String mainlandPhone = normalizedPhone.substring(3);
                if (!mainlandPhone.equals(loginName)) {
                    return users.findByPhoneNumber(mainlandPhone);
                }
            }
        } catch (BusinessException ignored) {
            // A non-phone login name has already been checked as a username.
        }
        return Optional.empty();
    }

    private TokenDigest digest(String rawToken) {
        return new TokenDigest(tokenCodec.sha256(rawToken));
    }

    private static boolean isActive(UserAccount user) {
        return "ACTIVE".equalsIgnoreCase(user.status());
    }

    private static boolean isActiveCompany(UserAccount user) {
        return isActive(user) && user.accountType() == UserAccountType.COMPANY;
    }

    private static boolean sameAuthenticatedAccount(UserAccount authenticated, UserAccount locked) {
        return isActiveCompany(locked)
            && Objects.equals(locked.id(), authenticated.id())
            && Objects.equals(locked.authVersion(), authenticated.authVersion())
            && Objects.equals(locked.passwordHash(), authenticated.passwordHash());
    }

    private static boolean validRootSession(
        WebSession webSession,
        LobbySession lobbySession,
        Instant now
    ) {
        return lobbySession.webSessionId() != null
            && !lobbySession.webSessionId().isBlank()
            && WebSession.ACTIVE.equals(webSession.status())
            && webSession.expiresAt().isAfter(now)
            && Objects.equals(webSession.sessionId(), lobbySession.webSessionId())
            && Objects.equals(webSession.userId(), lobbySession.userId())
            && Objects.equals(
                webSession.accountAuthVersion(),
                lobbySession.accountAuthVersion()
            );
    }

    private static boolean validCompanyAccount(
        UserAccount user,
        LobbySession lobbySession,
        WebSession webSession
    ) {
        return isActiveCompany(user)
            && Objects.equals(user.id(), lobbySession.userId())
            && Objects.equals(user.id(), webSession.userId())
            && Objects.equals(user.authVersion(), lobbySession.accountAuthVersion())
            && Objects.equals(user.authVersion(), webSession.accountAuthVersion());
    }

    private static BusinessException invalidCredentials() {
        return new BusinessException(
            "COLLABORATION_AUTH_INVALID_CREDENTIAL",
            "账号或凭据无效",
            HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException invalidLobbySession() {
        return new BusinessException(
            "COLLABORATION_LOBBY_SESSION_INVALID",
            "登录状态无效或已过期",
            HttpStatus.UNAUTHORIZED
        );
    }
}
