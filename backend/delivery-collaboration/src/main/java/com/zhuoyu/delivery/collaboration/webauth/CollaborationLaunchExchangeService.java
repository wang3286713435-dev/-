package com.zhuoyu.delivery.collaboration.webauth;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.security.csrf.CsrfNonceService;
import com.zhuoyu.delivery.collaboration.session.domain.LaunchTicket;
import com.zhuoyu.delivery.collaboration.session.domain.LobbySession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLaunchTicketRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLobbySessionRepository;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CollaborationLaunchExchangeService {

    private final JdbcLaunchTicketRepository launchTickets;
    private final WebSessionStore webSessions;
    private final JdbcLobbySessionRepository lobbySessions;
    private final CollaborationApplicationService collaborationService;
    private final CsrfNonceService csrfNonces;
    private final CollaborationTokenCodec tokenCodec;
    private final Clock clock;

    public CollaborationLaunchExchangeService(
        JdbcLaunchTicketRepository launchTickets,
        WebSessionStore webSessions,
        JdbcLobbySessionRepository lobbySessions,
        CollaborationApplicationService collaborationService,
        CsrfNonceService csrfNonces,
        CollaborationTokenCodec tokenCodec,
        Clock clock
    ) {
        this.launchTickets = launchTickets;
        this.webSessions = webSessions;
        this.lobbySessions = lobbySessions;
        this.collaborationService = collaborationService;
        this.csrfNonces = csrfNonces;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
    }

    /**
     * Atomically turns a one-use DataHub launch ticket into a browser lobby
     * cookie, a project-bound workspace and one CSRF nonce. A failure at any
     * stage rolls the consumed ticket and every newly-created row back.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CollaborationWebAuthDtos.IssuedLaunchExchange exchange(String rawLaunchId) {
        if (!hasText(rawLaunchId)) {
            throw invalidLaunch();
        }
        Instant now = clock.instant();
        try {
            TokenDigest launchDigest = new TokenDigest(tokenCodec.sha256(rawLaunchId));
            LaunchTicket candidate = launchTickets
                .findExchangeCandidate(launchDigest, now)
                .orElseThrow(CollaborationLaunchExchangeService::invalidLaunch);
            var resolvedTarget = collaborationService.resolveStoredLaunchTarget(
                candidate.projectId(),
                candidate.target(),
                candidate.jobId(),
                candidate.targetPath()
            );
            if (resolvedTarget == null
                || !Objects.equals(resolvedTarget.targetPath(), candidate.targetPath())) {
                throw invalidLaunch();
            }
            WebSession rootSession = requireExactRootSession(candidate, now);
            LaunchTicket launch = launchTickets.consume(launchDigest, now)
                .filter(consumed -> sameImmutableBinding(candidate, consumed))
                .filter(consumed -> validRootSession(rootSession, consumed, now))
                .orElseThrow(CollaborationLaunchExchangeService::invalidLaunch);
            Instant expiresAt = earlierOf(
                rootSession.expiresAt(),
                now.plus(CollaborationWebAuthService.LOBBY_SESSION_TTL)
            );
            String rawLobbyToken = tokenCodec.randomToken();
            lobbySessions.insert(new LobbySession.New(
                new TokenDigest(tokenCodec.sha256(rawLobbyToken)),
                launch.userId(),
                launch.webSessionId(),
                launch.accountAuthVersion(),
                expiresAt
            ));
            var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
                launch.userId(),
                UserAccountType.COMPANY,
                launch.webSessionId(),
                launch.accountAuthVersion(),
                expiresAt
            );
            var workspace = collaborationService.enterBoundProjectAtomically(
                lobbyUser,
                launch.projectId(),
                resolvedTarget.targetPath()
            );
            var csrf = csrfNonces.issue(
                launch.webSessionId(),
                launch.userId(),
                launch.accountAuthVersion()
            );
            return new CollaborationWebAuthDtos.IssuedLaunchExchange(
                rawLobbyToken,
                new CollaborationWebAuthDtos.LaunchExchangeSession(
                    workspace.projectId(),
                    workspace.projectName(),
                    workspace.roleCode(),
                    workspace.roleName(),
                    workspace.targetPath(),
                    workspace.expiresAt(),
                    csrf.nonce(),
                    csrf.expiresAt()
                ),
                Duration.between(now, expiresAt)
            );
        } catch (BusinessException exception) {
            throw invalidLaunch();
        }
    }

    private WebSession requireExactRootSession(LaunchTicket launch, Instant now) {
        if (!webSessions.claimIfActive(
            launch.webSessionId(),
            launch.userId(),
            launch.accountAuthVersion(),
            now
        )) {
            throw invalidLaunch();
        }
        return webSessions.findActive(launch.webSessionId())
            .filter(session -> validRootSession(session, launch, now))
            .orElseThrow(CollaborationLaunchExchangeService::invalidLaunch);
    }

    private static boolean validRootSession(
        WebSession session,
        LaunchTicket launch,
        Instant now
    ) {
        return WebSession.ACTIVE.equals(session.status())
            && session.expiresAt().isAfter(now)
            && Objects.equals(session.sessionId(), launch.webSessionId())
            && Objects.equals(session.userId(), launch.userId())
            && Objects.equals(session.accountAuthVersion(), launch.accountAuthVersion());
    }

    private static boolean sameImmutableBinding(LaunchTicket expected, LaunchTicket consumed) {
        return Objects.equals(expected.id(), consumed.id())
            && Objects.equals(expected.webSessionId(), consumed.webSessionId())
            && Objects.equals(expected.userId(), consumed.userId())
            && Objects.equals(expected.accountAuthVersion(), consumed.accountAuthVersion())
            && Objects.equals(expected.projectId(), consumed.projectId())
            && Objects.equals(expected.target(), consumed.target())
            && Objects.equals(expected.audience(), consumed.audience())
            && Objects.equals(expected.targetPath(), consumed.targetPath())
            && Objects.equals(expected.jobId(), consumed.jobId())
            && Objects.equals(expected.expiresAt(), consumed.expiresAt());
    }

    private static Instant earlierOf(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static BusinessException invalidLaunch() {
        return new BusinessException(
            "COLLABORATION_LAUNCH_INVALID",
            "跳转票据无效、已过期或已使用",
            HttpStatus.UNAUTHORIZED
        );
    }
}
