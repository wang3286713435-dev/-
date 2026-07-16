package com.zhuoyu.delivery.collaboration.webauth;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.session.domain.LobbySession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLobbySessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CollaborationWebAuthService {

    static final Duration LOBBY_SESSION_TTL = Duration.ofHours(8);

    private final UserAccountRepository users;
    private final JdbcLobbySessionRepository sessions;
    private final JdbcWorkspaceSessionRepository workspaceSessions;
    private final PasswordEncoder passwordEncoder;
    private final CollaborationTokenCodec tokenCodec;
    private final PhoneNumberNormalizer phoneNumberNormalizer;
    private final Clock clock;
    private final String dummyPasswordHash;

    public CollaborationWebAuthService(
        UserAccountRepository users,
        JdbcLobbySessionRepository sessions,
        JdbcWorkspaceSessionRepository workspaceSessions,
        PasswordEncoder passwordEncoder,
        CollaborationTokenCodec tokenCodec,
        PhoneNumberNormalizer phoneNumberNormalizer,
        Clock clock
    ) {
        this.users = users;
        this.sessions = sessions;
        this.workspaceSessions = workspaceSessions;
        this.passwordEncoder = passwordEncoder;
        this.tokenCodec = tokenCodec;
        this.phoneNumberNormalizer = phoneNumberNormalizer;
        this.clock = clock;
        // A missing account still performs one real password-hash comparison.
        // This prevents the fast failure path from revealing account existence.
        this.dummyPasswordHash = passwordEncoder.encode(tokenCodec.randomToken());
    }

    @Transactional
    public CollaborationWebAuthDtos.IssuedLobbySession passwordLogin(String loginName, String password) {
        String normalizedLoginName = loginName == null ? "" : loginName.trim();
        Optional<UserAccount> candidate = findLoginCandidate(normalizedLoginName);
        String passwordHash = candidate.map(UserAccount::passwordHash).orElse(dummyPasswordHash);
        boolean passwordMatches = matchesSafely(password, passwordHash);

        UserAccount user = candidate.orElse(null);
        if (!passwordMatches || user == null || !isActive(user)) {
            throw invalidCredentials();
        }

        Instant now = clock.instant();
        Instant expiresAt = now.plus(LOBBY_SESSION_TTL);
        String rawToken = tokenCodec.randomToken();
        TokenDigest tokenDigest = new TokenDigest(tokenCodec.sha256(rawToken));
        sessions.insert(new LobbySession.New(tokenDigest, user.id(), expiresAt));
        users.updateLastLoginAt(user.id());

        return new CollaborationWebAuthDtos.IssuedLobbySession(
            rawToken,
            new CollaborationWebAuthDtos.CollaborationLoginSession(
                user.id(),
                user.displayName(),
                user.accountType(),
                expiresAt
            ),
            LOBBY_SESSION_TTL
        );
    }

    @Transactional
    public CollaborationWebAuthDtos.LobbyUser requireLobbyUser(String rawCookie) {
        if (rawCookie == null || rawCookie.isBlank()) {
            throw invalidLobbySession();
        }

        Instant now = clock.instant();
        TokenDigest tokenDigest = digest(rawCookie);
        LobbySession session = sessions.findActive(tokenDigest, now)
            .orElseThrow(CollaborationWebAuthService::invalidLobbySession);
        UserAccount user = users.findById(session.userId())
            .filter(CollaborationWebAuthService::isActive)
            .orElseThrow(CollaborationWebAuthService::invalidLobbySession);

        // The conditional touch is also the final authorization gate. If a
        // concurrent logout/revocation won after findActive, it updates zero
        // rows and this request must not keep using the stale session.
        if (!sessions.touch(tokenDigest, now)) {
            throw invalidLobbySession();
        }
        return new CollaborationWebAuthDtos.LobbyUser(user.id(), user.accountType());
    }

    @Transactional
    public void logout(String rawCookie) {
        if (rawCookie == null || rawCookie.isBlank()) {
            return;
        }
        Instant now = clock.instant();
        TokenDigest tokenDigest = digest(rawCookie);
        Optional<LobbySession> activeSession = sessions.findActive(tokenDigest, now);
        sessions.revoke(tokenDigest, now);
        activeSession.ifPresent(session -> workspaceSessions.revokeActiveForUser(session.userId(), now));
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
