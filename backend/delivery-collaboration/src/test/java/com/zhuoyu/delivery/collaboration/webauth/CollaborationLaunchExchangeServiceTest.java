package com.zhuoyu.delivery.collaboration.webauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.security.csrf.CsrfNonceService;
import com.zhuoyu.delivery.collaboration.security.csrf.IssuedCsrfNonce;
import com.zhuoyu.delivery.collaboration.session.domain.LaunchTicket;
import com.zhuoyu.delivery.collaboration.session.domain.LobbySession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLaunchTicketRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLobbySessionRepository;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

class CollaborationLaunchExchangeServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-28T06:00:00Z");
    private static final String SID = "sid-datahub-a";
    private static final String RAW_LAUNCH = "one-time-launch-ticket";

    private JdbcLaunchTicketRepository launchTickets;
    private WebSessionStore webSessions;
    private JdbcLobbySessionRepository lobbySessions;
    private CollaborationApplicationService collaborationService;
    private CsrfNonceService csrfNonces;
    private CollaborationTokenCodec tokenCodec;
    private CollaborationLaunchExchangeService service;

    @BeforeEach
    void setUp() {
        launchTickets = mock(JdbcLaunchTicketRepository.class);
        webSessions = mock(WebSessionStore.class);
        lobbySessions = mock(JdbcLobbySessionRepository.class);
        collaborationService = mock(CollaborationApplicationService.class);
        csrfNonces = mock(CsrfNonceService.class);
        tokenCodec = new CollaborationTokenCodec();
        service = new CollaborationLaunchExchangeService(
            launchTickets,
            webSessions,
            lobbySessions,
            collaborationService,
            csrfNonces,
            tokenCodec,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void exchangeUsesReadCommittedSoMembershipReconciliationCannotLeaveAnOldSnapshot() throws Exception {
        Transactional transactional = CollaborationLaunchExchangeService.class
            .getDeclaredMethod("exchange", String.class)
            .getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
        assertThat(transactional.isolation()).isEqualTo(Isolation.READ_COMMITTED);
    }

    @Test
    void createsOneSameSidLobbyWorkspaceAndCsrfWithoutReturningAnyWorkspaceSecret() {
        LaunchTicket launch = launchTicket("/p/503/bim?jobId=12");
        when(launchTickets.findExchangeCandidate(
            new TokenDigest(tokenCodec.sha256(RAW_LAUNCH)),
            NOW
        )).thenReturn(Optional.of(launch));
        when(launchTickets.consume(
            new TokenDigest(tokenCodec.sha256(RAW_LAUNCH)),
            NOW
        )).thenReturn(Optional.of(launch));
        when(collaborationService.resolveStoredLaunchTarget(
            503L, "BIM", 12L, "/p/503/bim?jobId=12"
        ))
            .thenReturn(new CollaborationApplicationService.ResolvedLaunchTarget(
                "BIM", 12L, "/p/503/bim?jobId=12"
            ));
        when(webSessions.claimIfActive(SID, 9L, 4L, NOW)).thenReturn(true);
        when(webSessions.findActive(SID)).thenReturn(Optional.of(new WebSession(
            SID, 9L, 4L, "refresh-hash", WebSession.ACTIVE, NOW.plusSeconds(7200)
        )));
        when(collaborationService.enterBoundProjectAtomically(
            any(CollaborationWebAuthDtos.LobbyUser.class),
            org.mockito.ArgumentMatchers.eq(503L),
            org.mockito.ArgumentMatchers.eq("/p/503/bim?jobId=12")
        )).thenReturn(new CollaborationDtos.BoundWorkspaceResponse(
            503L,
            "C塔项目",
            "PROJECT_OWNER",
            "项目负责人",
            "/p/503/bim?jobId=12",
            NOW.plusSeconds(1800)
        ));
        when(csrfNonces.issue(SID, 9L, 4L)).thenReturn(
            new IssuedCsrfNonce("csrf-launch-a", NOW.plusSeconds(600))
        );

        var issued = service.exchange(RAW_LAUNCH);

        assertThat(issued.rawToken()).isNotBlank().isNotEqualTo(RAW_LAUNCH);
        assertThat(issued.maxAge()).isEqualTo(java.time.Duration.ofHours(2));
        assertThat(issued.session()).isEqualTo(new CollaborationWebAuthDtos.LaunchExchangeSession(
            503L,
            "C塔项目",
            "PROJECT_OWNER",
            "项目负责人",
            "/p/503/bim?jobId=12",
            NOW.plusSeconds(1800),
            "csrf-launch-a",
            NOW.plusSeconds(600)
        ));
        ArgumentCaptor<LobbySession.New> lobby = ArgumentCaptor.forClass(LobbySession.New.class);
        verify(lobbySessions).insert(lobby.capture());
        assertThat(lobby.getValue().userId()).isEqualTo(9L);
        assertThat(lobby.getValue().webSessionId()).isEqualTo(SID);
        assertThat(lobby.getValue().accountAuthVersion()).isEqualTo(4L);
        assertThat(lobby.getValue().expiresAt()).isEqualTo(NOW.plusSeconds(7200));
        ArgumentCaptor<CollaborationWebAuthDtos.LobbyUser> user =
            ArgumentCaptor.forClass(CollaborationWebAuthDtos.LobbyUser.class);
        verify(collaborationService).enterBoundProjectAtomically(
            user.capture(),
            org.mockito.ArgumentMatchers.eq(503L),
            org.mockito.ArgumentMatchers.eq("/p/503/bim?jobId=12")
        );
        assertThat(user.getValue().webSessionId()).isEqualTo(SID);
        assertThat(user.getValue().expiresAt()).isEqualTo(NOW.plusSeconds(7200));
        InOrder order = inOrder(
            launchTickets,
            collaborationService,
            webSessions,
            lobbySessions,
            csrfNonces
        );
        order.verify(launchTickets).findExchangeCandidate(
            new TokenDigest(tokenCodec.sha256(RAW_LAUNCH)),
            NOW
        );
        order.verify(collaborationService).resolveStoredLaunchTarget(
            503L, "BIM", 12L, "/p/503/bim?jobId=12"
        );
        order.verify(webSessions).claimIfActive(SID, 9L, 4L, NOW);
        order.verify(webSessions).findActive(SID);
        order.verify(launchTickets).consume(
            new TokenDigest(tokenCodec.sha256(RAW_LAUNCH)),
            NOW
        );
        order.verify(lobbySessions).insert(any());
        order.verify(collaborationService).enterBoundProjectAtomically(any(),
            org.mockito.ArgumentMatchers.eq(503L),
            org.mockito.ArgumentMatchers.eq("/p/503/bim?jobId=12"));
        order.verify(csrfNonces).issue(SID, 9L, 4L);
    }

    @Test
    void rejectsAConsumedTicketWhenItsRootSessionNoLongerMatches() {
        when(launchTickets.findExchangeCandidate(any(), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(launchTicket("/p/503/overview")));
        when(collaborationService.resolveStoredLaunchTarget(
            503L, "HOME", null, "/p/503/overview"
        ))
            .thenReturn(new CollaborationApplicationService.ResolvedLaunchTarget(
                "HOME", null, "/p/503/overview"
            ));
        when(webSessions.claimIfActive(SID, 9L, 4L, NOW)).thenReturn(true);
        when(webSessions.findActive(SID)).thenReturn(Optional.of(new WebSession(
            SID, 10L, 4L, "refresh-hash", WebSession.ACTIVE, NOW.plusSeconds(7200)
        )));

        assertThatThrownBy(() -> service.exchange(RAW_LAUNCH))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_LAUNCH_INVALID");

        verify(lobbySessions, never()).insert(any());
        verify(collaborationService, never()).enterBoundProjectAtomically(any(), any(), any());
        verify(csrfNonces, never()).issue(any(), any(), any());
    }

    @Test
    void rejectsAStoredTargetPathThatNoLongerMatchesTheServerResolvedTarget() {
        when(launchTickets.findExchangeCandidate(any(), org.mockito.ArgumentMatchers.eq(NOW)))
            .thenReturn(Optional.of(launchTicket("/p/503/overview")));
        when(collaborationService.resolveStoredLaunchTarget(
            503L, "HOME", null, "/p/503/overview"
        ))
            .thenReturn(new CollaborationApplicationService.ResolvedLaunchTarget(
                "HOME", null, "/p/503/bim?jobId=99"
            ));

        assertThatThrownBy(() -> service.exchange(RAW_LAUNCH))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_LAUNCH_INVALID");

        verify(webSessions, never()).claimIfActive(any(), any(), any(), any());
        verify(lobbySessions, never()).insert(any());
        verify(collaborationService, never()).enterBoundProjectAtomically(any(), any(), any());
        verify(csrfNonces, never()).issue(any(), any(), any());
    }

    private LaunchTicket launchTicket(String targetPath) {
        return new LaunchTicket(
            31L,
            SID,
            9L,
            4L,
            503L,
            targetPath.contains("/bim") ? "BIM" : "HOME",
            LaunchTicket.COLLAB_AUDIENCE,
            targetPath,
            targetPath.contains("/bim") ? 12L : null,
            NOW.plusSeconds(60),
            NOW
        );
    }
}
