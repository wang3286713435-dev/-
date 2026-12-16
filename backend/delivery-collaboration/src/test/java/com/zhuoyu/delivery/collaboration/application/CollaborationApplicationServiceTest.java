package com.zhuoyu.delivery.collaboration.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectMembershipGuard;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamWriteGuard;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService;
import com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationService;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.WorkspaceSession;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLaunchTicketRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcViewerSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.ArchivedProjectReadRepository;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository.LightweightJobRecord;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

class CollaborationApplicationServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-13T10:00:00Z");
    private static final String WEB_SESSION_ID = "sid-123456789012345678901234567890123456789";
    private static final long ACCOUNT_AUTH_VERSION = 1L;

    private SecurityPrincipalAccessor principalAccessor;
    private ProjectAccessApplicationService projectAccess;
    private ProjectAuthorizationApplicationService projectAuthorization;
    private UserAccountRepository userAccounts;
    private WebSessionStore webSessions;
    private LightweightJobRepository jobs;
    private RevisionPreviewSourceService revisionSources;
    private JdbcLaunchTicketRepository launchTickets;
    private JdbcWorkspaceSessionRepository workspaceSessions;
    private JdbcViewerSessionRepository viewerSessions;
    private ProjectSpaceRepository projectSpaces;
    private ProjectSpaceInitializationService projectSpaceInitialization;
    private ProjectTeamReconciliationService teamReconciliation;
    private ProjectTeamWriteGuard teamWriteGuard;
    private ProjectMembershipGuard membershipGuard;
    private ProjectMembershipRepository projectMemberships;
    private ProjectRoleRepository projectRoles;
    private BoundWorkspaceIdentityProvider boundIdentityProvider;
    private ArchivedProjectReadRepository archivedProjectReads;
    private CollaborationMessagingProperties messagingProperties;
    private CollaborationMessagingService messagingService;
    private ProjectAuditService audit;
    private NamedParameterJdbcTemplate jdbcTemplate;
    private CollaborationTokenCodec codec;
    private CollaborationApplicationService service;

    @BeforeEach
    void setUp() {
        principalAccessor = mock(SecurityPrincipalAccessor.class);
        projectAccess = mock(ProjectAccessApplicationService.class);
        projectAuthorization = mock(ProjectAuthorizationApplicationService.class);
        userAccounts = mock(UserAccountRepository.class);
        webSessions = mock(WebSessionStore.class);
        jobs = mock(LightweightJobRepository.class);
        revisionSources = mock(RevisionPreviewSourceService.class);
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbcTemplate = new NamedParameterJdbcTemplate(dataSource);
        createSessionTables(jdbcTemplate);
        launchTickets = new JdbcLaunchTicketRepository(jdbcTemplate);
        workspaceSessions = new JdbcWorkspaceSessionRepository(jdbcTemplate);
        viewerSessions = new JdbcViewerSessionRepository(jdbcTemplate);
        projectSpaces = mock(ProjectSpaceRepository.class);
        projectSpaceInitialization = mock(ProjectSpaceInitializationService.class);
        teamReconciliation = mock(ProjectTeamReconciliationService.class);
        teamWriteGuard = mock(ProjectTeamWriteGuard.class);
        membershipGuard = mock(ProjectMembershipGuard.class);
        projectMemberships = mock(ProjectMembershipRepository.class);
        projectRoles = mock(ProjectRoleRepository.class);
        boundIdentityProvider = mock(BoundWorkspaceIdentityProvider.class);
        archivedProjectReads = mock(ArchivedProjectReadRepository.class);
        messagingProperties = new CollaborationMessagingProperties();
        messagingProperties.setEnabled(true);
        messagingService = mock(CollaborationMessagingService.class);
        audit = mock(ProjectAuditService.class);
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(activeProjectSpace()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(activeMember());
        when(projectMemberships.findInternalByProjectAndUserForUpdate(503L, 7L))
            .thenReturn(Optional.of(activeMember()));
        when(projectRoles.findActiveForMember(503L, 81L)).thenReturn(List.of(participantRole()));
        when(projectRoles.findActiveForMemberForUpdate(503L, 81L)).thenReturn(List.of(participantRole()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            ),
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "TEAM", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(teamReconciliation.reconcileMember(503L, 7L)).thenReturn(unchangedReconciliation());
        when(teamReconciliation.reconcileMemberCommitted(503L, 7L)).thenReturn(unchangedReconciliation());
        when(webSessions.claimIfActive(WEB_SESSION_ID, 7L, ACCOUNT_AUTH_VERSION, NOW))
            .thenReturn(true);
        codec = new CollaborationTokenCodec();
        CollaborationProperties properties = new CollaborationProperties();
        service = new CollaborationApplicationService(
            principalAccessor, projectAccess, projectAuthorization, userAccounts, webSessions, jobs, revisionSources,
            launchTickets, workspaceSessions, viewerSessions,
            projectSpaces, projectSpaceInitialization, teamReconciliation, teamWriteGuard, membershipGuard, projectRoles,
            boundIdentityProvider,
            archivedProjectReads,
            new CollaborationMessagingFeatureGate(messagingProperties),
            messagingService,
            boundWorkspaceTransactions(),
            codec, properties,
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit
        );
    }

    @Test
    void projectEntryDoesNotHoldAnOuterTransactionWhileCommittedReconciliationRuns() throws Exception {
        Transactional defaultEntry = CollaborationApplicationService.class
            .getMethod("enterBoundProject", CollaborationWebAuthDtos.LobbyUser.class, Long.class)
            .getAnnotation(Transactional.class);
        Transactional targetedEntry = CollaborationApplicationService.class
            .getMethod(
                "enterBoundProject",
                CollaborationWebAuthDtos.LobbyUser.class,
                Long.class,
                String.class
            )
            .getAnnotation(Transactional.class);

        assertThat(defaultEntry).isNull();
        assertThat(targetedEntry).isNull();

        Transactional atomicEntry = CollaborationApplicationService.class
            .getMethod(
                "enterBoundProjectAtomically",
                CollaborationWebAuthDtos.LobbyUser.class,
                Long.class,
                String.class
            )
            .getAnnotation(Transactional.class);
        assertThat(atomicEntry).isNotNull();
        assertThat(atomicEntry.propagation()).isEqualTo(Propagation.MANDATORY);
    }

    @Test
    void inaccessibleProjectKeepsHiddenBoundaryBeforePermissionLookup() {
        when(principalAccessor.requireCurrentPrincipal()).thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "项目不存在",
            org.springframework.http.HttpStatus.NOT_FOUND
        ));

        assertThatThrownBy(() -> service.createLaunchTicket(
            503L,
            new CollaborationDtos.LaunchRequest("HOME", null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_PROJECT_NOT_FOUND");

        verify(projectAuthorization, never()).requireAllowed(
            7L,
            503L,
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        );
        assertThat(launchTicketCount()).isZero();
    }

    @Test
    void accessibleProjectWithoutCentralCollaborationPermissionCannotCreateLaunchTicket() {
        when(principalAccessor.requireCurrentPrincipal()).thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "当前项目角色没有执行该操作的权限",
            org.springframework.http.HttpStatus.FORBIDDEN
        )).when(projectAuthorization).requireAllowed(
            7L,
            503L,
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        );

        assertThatThrownBy(() -> service.createLaunchTicket(
            503L,
            new CollaborationDtos.LaunchRequest("HOME", null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_PROJECT_PERMISSION_FORBIDDEN");

        var order = inOrder(projectAccess, projectAuthorization);
        order.verify(projectAccess).requireAccessibleProject(7L, 503L);
        order.verify(projectAuthorization).requireAllowed(
            7L,
            503L,
            "COLLAB:ENTER:PROJECT",
            "PROJECT"
        );
        assertThat(launchTicketCount()).isZero();
    }

    @Test
    void createsSixtySecondSessionBoundOneTimeLaunchForReadyProjectModel() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));

        var response = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("BIM", 12L));

        assertThat(response.expiresAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(response.launchUrl()).startsWith("https://collab.zhuoyusmart.top/launch#launchId=");
        String launchId = response.launchUrl().substring(response.launchUrl().indexOf('=') + 1);
        assertThat(launchTickets.consume(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(codec.sha256(launchId)),
            NOW
        )).hasValueSatisfying(ticket -> {
            assertThat(ticket.webSessionId()).isEqualTo(WEB_SESSION_ID);
            assertThat(ticket.accountAuthVersion()).isEqualTo(ACCOUNT_AUTH_VERSION);
            assertThat(ticket.audience()).isEqualTo("COLLAB");
            assertThat(ticket.targetPath()).isEqualTo("/p/503/bim?jobId=12");
        });
        assertThat(launchTickets.consume(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(codec.sha256(launchId)),
            NOW
        )).isEmpty();
    }

    @Test
    void createsProjectAndConversationBoundMessageLaunchTicket() {
        String conversationId = "cnv_0123456789abcdef0123456789abcdef";
        when(principalAccessor.requireCurrentPrincipal()).thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());

        var response = service.createLaunchTicket(
            503L,
            new CollaborationDtos.LaunchRequest("MESSAGES", null, conversationId)
        );

        String launchId = response.launchUrl().substring(response.launchUrl().indexOf('=') + 1);
        assertThat(launchTickets.consume(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(codec.sha256(launchId)),
            NOW
        )).hasValueSatisfying(ticket -> {
            assertThat(ticket.target()).isEqualTo("MESSAGES");
            assertThat(ticket.jobId()).isNull();
            assertThat(ticket.targetPath())
                .isEqualTo("/p/503/messages?conversationId=" + conversationId);
        });
        verify(messagingService).requireVisibleConversationWithContext(
            eq(503L),
            eq(conversationId),
            argThat(context -> Objects.equals(context.userId(), 7L)
                && Objects.equals(context.projectId(), 503L)
                && Objects.equals(context.memberId(), 81L)
                && context.memberAuthVersion() == 4L)
        );
    }

    @Test
    void rejectsMessageLaunchWithoutAnOpaqueConversationBinding() {
        when(principalAccessor.requireCurrentPrincipal()).thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());

        assertThatThrownBy(() -> service.createLaunchTicket(
            503L,
            new CollaborationDtos.LaunchRequest("MESSAGES", null, "../other-project")
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_TARGET_INVALID");

        verify(messagingService, never()).requireVisibleConversationWithContext(any(), any(), any());
        assertThat(launchTicketCount()).isZero();
    }

    @Test
    void validatesPersistedMessageTargetWithoutReconstructingItFromClientInput() {
        String path = "/p/503/messages?conversationId=cnv_0123456789abcdef0123456789abcdef";

        assertThat(service.resolveStoredLaunchTarget(503L, "MESSAGES", null, path))
            .isEqualTo(new CollaborationApplicationService.ResolvedLaunchTarget(
                "MESSAGES",
                null,
                path
            ));
        assertThatThrownBy(() -> service.resolveStoredLaunchTarget(
            503L,
            "MESSAGES",
            null,
            path + "&projectId=504"
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_TARGET_INVALID");
    }

    @Test
    void sidLessAuthenticatedPrincipalFailsClosedBeforeProjectAccess() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(new AuthenticatedPrincipal(7L, "manager", 503L, ACCOUNT_AUTH_VERSION, null));

        assertThatThrownBy(() -> service.createLaunchTicket(
            503L, new CollaborationDtos.LaunchRequest("HOME", null)
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus().value()).isEqualTo(401))
            .extracting("code")
            .isEqualTo("CORE_AUTH_SESSION_EXPIRED");
        verify(projectAccess, never()).requireAccessibleProject(7L, 503L);
    }

    @Test
    void revokedRootSessionCannotCreateANewLaunchTicket() {
        when(principalAccessor.requireCurrentPrincipal()).thenReturn(boundPrincipal());
        when(webSessions.claimIfActive(WEB_SESSION_ID, 7L, ACCOUNT_AUTH_VERSION, NOW))
            .thenReturn(false);

        assertThatThrownBy(() -> service.createLaunchTicket(
            503L,
            new CollaborationDtos.LaunchRequest("HOME", null)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_AUTH_SESSION_EXPIRED");

        verify(projectAccess, never()).requireAccessibleProject(7L, 503L);
    }

    @Test
    void dataHubLaunchRejectsDisabledUserThroughSecurityPrincipalAccessor() {
        when(userAccounts.findById(7L)).thenReturn(Optional.of(new UserAccount(
            7L, "manager", "hash", "张经理", "DISABLED", "13800000000", "项目部", NOW
        )));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            boundPrincipal(), null, List.of()
        ));
        var guardedService = new CollaborationApplicationService(
            new SecurityPrincipalAccessor(userAccounts),
            projectAccess,
            projectAuthorization,
            userAccounts,
            webSessions,
            jobs,
            revisionSources,
            launchTickets,
            workspaceSessions,
            viewerSessions,
            projectSpaces,
            projectSpaceInitialization,
            teamReconciliation,
            teamWriteGuard,
            membershipGuard,
            projectRoles,
            boundIdentityProvider,
            archivedProjectReads,
            new CollaborationMessagingFeatureGate(messagingProperties),
            messagingService,
            boundWorkspaceTransactions(),
            codec,
            new CollaborationProperties(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit
        );

        try {
            assertThatThrownBy(() -> guardedService.createLaunchTicket(
                503L, new CollaborationDtos.LaunchRequest("HOME", null)
            ))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo("CORE_AUTH_DISABLED");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void choosesLatestReadyProjectModelWhenDataHubDoesNotKnowJobId() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(jobs.findReadyModels(List.of(503L))).thenReturn(List.of(
            new LightweightJobRepository.ReadyModelRecord(
                503L, 88L, "asset", "C塔.ifc", "BIM_MODEL", 2048L, "V1", 33L,
                "ctower-ready", "unique", "READY", 100, true, NOW.minusSeconds(5)
            )
        ));

        var response = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("BIM", null));

        String launchId = response.launchUrl().substring(response.launchUrl().indexOf('=') + 1);
        assertThat(launchTickets.consume(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(codec.sha256(launchId)),
            NOW
        )).get()
            .extracting(com.zhuoyu.delivery.collaboration.session.domain.LaunchTicket::targetPath)
            .isEqualTo("/p/503/bim?jobId=33");
    }

    @Test
    void exchangesLaunchOnceForThirtyMinuteProjectLockedWorkspaceSession() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(activeProjectSpace()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(activeMember());
        when(projectRoles.findActiveForMember(503L, 81L)).thenReturn(List.of(participantRole()));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);

        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThat(workspace.projectId()).isEqualTo(503L);
        assertThat(workspace.projectName()).isEqualTo("C塔项目");
        assertThat(workspace.roleCode()).isEqualTo("PARTICIPANT");
        assertThat(workspace.roleName()).isEqualTo("项目参与人");
        assertThat(workspace.targetPath()).isEqualTo("/p/503/overview");
        assertThat(workspace.expiresAt()).isEqualTo(NOW.plusSeconds(1800));
        assertThat(workspace.sessionToken()).hasSizeGreaterThanOrEqualTo(43);
        assertThat(workspaceSessions.findActive(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(
                codec.sha256(workspace.sessionToken())
            ),
            NOW
        )).hasValueSatisfying(session -> {
            assertThat(session.memberId()).isEqualTo(81L);
            assertThat(session.memberAuthVersion()).isEqualTo(4L);
        });
        assertThatThrownBy(() -> service.exchange(new CollaborationDtos.ExchangeRequest(launchId)))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_LAUNCH_INVALID");
    }

    @Test
    void persistedLaunchCanBeExchangedAfterApplicationServiceRecreation() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var restartedService = new CollaborationApplicationService(
            principalAccessor,
            projectAccess,
            projectAuthorization,
            userAccounts,
            webSessions,
            jobs,
            revisionSources,
            launchTickets,
            workspaceSessions,
            viewerSessions,
            projectSpaces,
            projectSpaceInitialization,
            teamReconciliation,
            teamWriteGuard,
            membershipGuard,
            projectRoles,
            boundIdentityProvider,
            archivedProjectReads,
            new CollaborationMessagingFeatureGate(messagingProperties),
            messagingService,
            boundWorkspaceTransactions(),
            codec,
            new CollaborationProperties(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit
        );

        assertThat(restartedService.exchange(new CollaborationDtos.ExchangeRequest(launchId)).projectId())
            .isEqualTo(503L);
    }

    @Test
    void entersAuthorizedLobbyProjectThroughTheSamePersistentWorkspaceGuard() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));

        var workspace = service.enterProject(7L, 503L);

        assertThat(workspace.projectId()).isEqualTo(503L);
        assertThat(workspace.roleCode()).isEqualTo("PARTICIPANT");
        assertThat(workspace.targetPath()).isEqualTo("/p/503/overview");
        assertThat(workspaceSessions.findActive(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(
                codec.sha256(workspace.sessionToken())
            ),
            NOW
        )).hasValueSatisfying(session -> {
            assertThat(session.userId()).isEqualTo(7L);
            assertThat(session.projectId()).isEqualTo(503L);
            assertThat(session.memberId()).isEqualTo(81L);
            assertThat(session.memberAuthVersion()).isEqualTo(4L);
        });
        verify(teamReconciliation).reconcileMemberCommitted(503L, 7L);
    }

    @Test
    void existingProjectRevocationIsReconciledBeforeCoreAccessCanRejectEntry() {
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "当前项目不存在或无权访问",
            org.springframework.http.HttpStatus.NOT_FOUND
        ));
        when(teamReconciliation.reconcileMemberCommitted(503L, 7L)).thenReturn(
            new ProjectTeamReconciliationService.MemberReconciliationResult(
                81L,
                ProjectTeamReconciliationService.Outcome.DISABLED,
                true
            )
        );
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );

        assertThatThrownBy(() -> service.enterBoundProject(lobbyUser, 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");

        verify(teamReconciliation).reconcileMemberCommitted(503L, 7L);
        verify(teamReconciliation, never()).reconcileMember(503L, 7L);
    }

    @Test
    void entersAProjectWithTheBoundAccountSessionWithoutReturningAWorkspaceSecret() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );

        var workspace = service.enterBoundProject(lobbyUser, 503L);

        assertThat(workspace.projectId()).isEqualTo(503L);
        assertThat(workspace.projectName()).isEqualTo("C塔项目");
        assertThat(workspace.roleCode()).isEqualTo("PARTICIPANT");
        assertThat(workspace.targetPath()).isEqualTo("/p/503/overview");
        assertThat(workspace.expiresAt()).isEqualTo(NOW.plusSeconds(1800));
        assertThat(workspaceSessions.findActiveBound(
            WEB_SESSION_ID,
            7L,
            ACCOUNT_AUTH_VERSION,
            503L,
            NOW
        )).hasValueSatisfying(session -> {
            assertThat(session.webSessionId()).isEqualTo(WEB_SESSION_ID);
            assertThat(session.memberId()).isEqualTo(81L);
            assertThat(session.memberAuthVersion()).isEqualTo(4L);
        });
    }

    @Test
    void atomicLaunchEntryReconcilesInsideTheExistingTransactionInsteadOfOpeningANewOne() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );

        var workspace = service.enterBoundProjectAtomically(
            lobbyUser,
            503L,
            "/p/503/overview"
        );

        assertThat(workspace.projectId()).isEqualTo(503L);
        verify(teamReconciliation).reconcileMember(503L, 7L);
        verify(teamReconciliation, never()).reconcileMemberCommitted(503L, 7L);
    }

    @Test
    void archivedInternalMemberCanReenterOnlyTheHistoricalMessagesPage() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "项目不存在",
            org.springframework.http.HttpStatus.NOT_FOUND
        ));
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(archivedProjectReads.findArchivedMessageWorkspace(503L, 7L))
            .thenReturn(Optional.of(archivedMessageWorkspace()));
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );

        var workspace = service.enterBoundProject(lobbyUser, 503L);

        assertThat(workspace.projectId()).isEqualTo(503L);
        assertThat(workspace.projectName()).isEqualTo("C塔项目");
        assertThat(workspace.roleCode()).isEqualTo("PARTICIPANT");
        assertThat(workspace.targetPath()).isEqualTo("/p/503/messages");
        assertThat(workspaceSessions.findActiveBound(
            WEB_SESSION_ID,
            7L,
            ACCOUNT_AUTH_VERSION,
            503L,
            NOW
        )).hasValueSatisfying(session -> {
            assertThat(session.memberId()).isEqualTo(81L);
            assertThat(session.memberAuthVersion()).isEqualTo(4L);
        });
        when(boundIdentityProvider.current()).thenReturn(Optional.of(
            new BoundWorkspaceIdentityProvider.Identity(
                WEB_SESSION_ID,
                7L,
                ACCOUNT_AUTH_VERSION
            )
        ));

        var context = service.requireContext(503L, null);

        assertThat(context.projectId()).isEqualTo(503L);
        assertThat(context.projectCode()).isEqualTo("CTOWER");
        assertThat(context.permissions()).containsExactly("CHAT:VIEW:PROJECT");
        assertThat(context.readyModels()).isEmpty();
        assertThat(context.defaultViewerJobId()).isNull();
        assertThat(context.archived()).isTrue();
        assertThat(context.readOnly()).isTrue();
        verify(teamReconciliation, never()).reconcileMember(503L, 7L);
        verify(projectSpaceInitialization, never()).initialize(503L, 7L);
    }

    @Test
    void archivedFallbackCannotBeUsedForAnExplicitNonMessageTarget() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "项目不存在",
            org.springframework.http.HttpStatus.NOT_FOUND
        ));
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(archivedProjectReads.findArchivedMessageWorkspace(503L, 7L))
            .thenReturn(Optional.of(archivedMessageWorkspace()));
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );

        assertThatThrownBy(() -> service.enterBoundProject(
            lobbyUser,
            503L,
            "/p/503/bim"
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"DEFAULT,false", "DEFAULT,true", "EXPLICIT,false", "EXPLICIT,true", "ATOMIC,false", "ATOMIC,true"})
    void simpleMembershipDenialIsNeverReplacedByMessagingOrSessionFailure(String entry, boolean messagesEnabled) {
        messagingProperties.setEnabled(messagesEnabled);
        when(projectAuthorization.usesSimpleProjectMembership()).thenReturn(true);
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND", "当前项目不存在或无权访问", org.springframework.http.HttpStatus.NOT_FOUND));
        var denial = new BusinessException("CORE_PROJECT_PERMISSION_FORBIDDEN", "无权访问该项目",
            org.springframework.http.HttpStatus.FORBIDDEN);
        doThrow(denial).when(projectAuthorization).requireAllowed(7L, 503L, "COLLAB:ENTER:PROJECT", "PROJECT");
        var lobby = new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COMPANY,
            WEB_SESSION_ID, ACCOUNT_AUTH_VERSION, NOW.plusSeconds(3600));

        assertThatThrownBy(() -> {
            switch (entry) {
                case "DEFAULT" -> service.enterBoundProject(lobby, 503L);
                case "EXPLICIT" -> service.enterBoundProject(lobby, 503L, "/p/503/messages");
                case "ATOMIC" -> service.enterBoundProjectAtomically(lobby, 503L, "/p/503/messages");
                default -> throw new IllegalArgumentException(entry);
            }
        }).isSameAs(denial);
        verify(archivedProjectReads, never()).findArchivedMessageWorkspace(503L, 7L);
        if (entry.equals("ATOMIC")) verify(teamReconciliation).reconcileMember(503L, 7L);
        else verify(teamReconciliation).reconcileMemberCommitted(503L, 7L);
        assertThat(workspaceSessions.findActiveBound(WEB_SESSION_ID, 7L, ACCOUNT_AUTH_VERSION, 503L, NOW)).isEmpty();
    }

    @Test
    void simpleRevocationBetweenEntryChecksCannotFallBackToMessages() {
        messagingProperties.setEnabled(false);
        when(projectAuthorization.usesSimpleProjectMembership()).thenReturn(true);
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project()).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND", "成员已移除", org.springframework.http.HttpStatus.NOT_FOUND));
        var denial = new BusinessException("CORE_PROJECT_PERMISSION_FORBIDDEN", "无权访问该项目",
            org.springframework.http.HttpStatus.FORBIDDEN);
        doThrow(denial).when(projectAuthorization).requireAllowed(7L, 503L, "COLLAB:ENTER:PROJECT", "PROJECT");
        var lobby = new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COMPANY,
            WEB_SESSION_ID, ACCOUNT_AUTH_VERSION, NOW.plusSeconds(3600));
        assertThatThrownBy(() -> service.enterBoundProject(lobby, 503L)).isSameAs(denial);
        verify(archivedProjectReads, never()).findArchivedMessageWorkspace(503L, 7L);
        assertThat(workspaceSessions.findActiveBound(WEB_SESSION_ID, 7L, ACCOUNT_AUTH_VERSION, 503L, NOW)).isEmpty();
    }

    @Test
    void simpleActiveMemberCanEnterWhileMessagingIsDisabled() {
        messagingProperties.setEnabled(false);
        when(projectAuthorization.usesSimpleProjectMembership()).thenReturn(true);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        var lobby = new CollaborationWebAuthDtos.LobbyUser(7L, UserAccountType.COMPANY,
            WEB_SESSION_ID, ACCOUNT_AUTH_VERSION, NOW.plusSeconds(3600));
        assertThat(service.enterBoundProject(lobby, 503L).projectId()).isEqualTo(503L);
        verify(archivedProjectReads, never()).findArchivedMessageWorkspace(503L, 7L);
    }

    @Test
    void disabledMessagingRejectsArchivedEntryBeforeWritingAWorkspace() {
        messagingProperties.setEnabled(false);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "项目不存在",
            org.springframework.http.HttpStatus.NOT_FOUND
        ));
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(archivedProjectReads.findArchivedMessageWorkspace(503L, 7L))
            .thenReturn(Optional.of(archivedMessageWorkspace()));
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );

        assertThatThrownBy(() -> service.enterBoundProject(lobbyUser, 503L))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus())
                .isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND))
            .extracting("code")
            .isEqualTo("FEATURE_DISABLED");
        assertThat(workspaceSessions.findActiveBound(
            WEB_SESSION_ID,
            7L,
            ACCOUNT_AUTH_VERSION,
            503L,
            NOW
        )).isEmpty();
    }

    @Test
    void disablingMessagingAlsoHidesAnExistingArchivedContext() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "项目不存在",
            org.springframework.http.HttpStatus.NOT_FOUND
        ));
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(archivedProjectReads.findArchivedMessageWorkspace(503L, 7L))
            .thenReturn(Optional.of(archivedMessageWorkspace()));
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );
        service.enterBoundProject(lobbyUser, 503L);
        when(boundIdentityProvider.current()).thenReturn(Optional.of(
            new BoundWorkspaceIdentityProvider.Identity(
                WEB_SESSION_ID,
                7L,
                ACCOUNT_AUTH_VERSION
            )
        ));
        messagingProperties.setEnabled(false);

        assertThatThrownBy(() -> service.requireContext(503L, null))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus())
                .isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND))
            .extracting("code")
            .isEqualTo("FEATURE_DISABLED");
    }

    @Test
    void revokedRootSessionCannotCreateAWorkspaceOrInitializeProjectState() {
        when(webSessions.claimIfActive(WEB_SESSION_ID, 7L, ACCOUNT_AUTH_VERSION, NOW))
            .thenReturn(false);

        assertBoundEntryFailsWithoutSideEffects(new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        ));
    }

    @Test
    void expiredRootSessionCannotCreateAWorkspaceOrInitializeProjectState() {
        when(webSessions.claimIfActive(WEB_SESSION_ID, 7L, ACCOUNT_AUTH_VERSION, NOW))
            .thenReturn(false);

        assertBoundEntryFailsWithoutSideEffects(new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(60)
        ));
    }

    @Test
    void mismatchedRootSessionCannotCreateAWorkspaceOrInitializeProjectState() {
        String foreignSessionId = "sid-foreign-123456789012345678901234567890";
        when(webSessions.claimIfActive(foreignSessionId, 7L, 2L, NOW))
            .thenReturn(false);

        assertBoundEntryFailsWithoutSideEffects(new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            foreignSessionId,
            2L,
            NOW.plusSeconds(3600)
        ));
    }

    @Test
    void staleLiveAccountVersionCannotInitializeProjectStateAfterRootClaim() {
        when(userAccounts.findById(7L)).thenReturn(Optional.of(new UserAccount(
            7L,
            "manager",
            "hash",
            "张经理",
            "ACTIVE",
            UserAccountType.COMPANY,
            "13800000000",
            "项目部",
            NOW,
            2L
        )));
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );

        assertThatThrownBy(() -> service.enterBoundProject(lobbyUser, 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");
        verify(userAccounts).findById(7L);
        assertNoProjectEntrySideEffects(lobbyUser);
    }

    @Test
    void externalEntryAndWorkspaceNeverRunInternalTeamReconciliation() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeExternalUser()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(externalMember());
        when(projectAuthorization.listEffectivePermissions(7L, 503L)).thenReturn(List.of(
            new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                "CHAT:VIEW:PROJECT", "查看项目消息", List.of("PROJECT")
            )
        ));

        var workspace = service.enterProject(7L, 503L);

        var context = service.requireContext(503L, workspace.sessionToken());
        assertThat(context.projectId()).isEqualTo(503L);
        assertThat(context.permissions()).doesNotContain("CHAT:VIEW:PROJECT");
        verify(teamReconciliation, never()).reconcileMember(503L, 7L);
        verify(teamReconciliation, never()).reconcileMemberCommitted(503L, 7L);
        verify(projectAuthorization, never()).listEffectivePermissions(7L, 503L);
    }

    @Test
    void browserCookieIdentityAuthorizesContextWithoutExposingTheWorkspaceSecret() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        var lobbyUser = new CollaborationWebAuthDtos.LobbyUser(
            7L,
            UserAccountType.COMPANY,
            WEB_SESSION_ID,
            ACCOUNT_AUTH_VERSION,
            NOW.plusSeconds(3600)
        );
        service.enterBoundProject(lobbyUser, 503L);
        when(boundIdentityProvider.current()).thenReturn(Optional.of(
            new BoundWorkspaceIdentityProvider.Identity(
                WEB_SESSION_ID,
                7L,
                ACCOUNT_AUTH_VERSION
            )
        ));

        var context = service.requireContext(503L, "legacy-header-must-not-win");

        assertThat(context.projectId()).isEqualTo(503L);
        assertThat(context.projectName()).isEqualTo("C塔项目");
    }

    @Test
    void workspaceReturnsStaleWhenLiveOwnerReconciliationChangesAuthorization() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(projectAdmin());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(teamReconciliation.reconcileMemberCommitted(503L, 7L))
            .thenReturn(ownerAlignedReconciliation());
        var workspace = service.enterProject(7L, 503L);

        assertThatThrownBy(() -> service.requireContext(503L, workspace.sessionToken()))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus().value()).isEqualTo(401))
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");
    }

    @Test
    void liveWorkspaceReconcilesRevocationBeforeCoreAccessCanShortCircuit() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        var workspace = service.enterProject(7L, 503L);
        clearInvocations(teamReconciliation, projectAccess);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenThrow(new BusinessException(
            "CORE_PROJECT_NOT_FOUND",
            "当前项目不存在或无权访问",
            org.springframework.http.HttpStatus.NOT_FOUND
        ));
        when(teamReconciliation.reconcileMemberCommitted(503L, 7L)).thenReturn(
            new ProjectTeamReconciliationService.MemberReconciliationResult(
                81L,
                ProjectTeamReconciliationService.Outcome.DISABLED,
                true
            )
        );

        assertThatThrownBy(() -> service.requireContext(503L, workspace.sessionToken()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");

        verify(teamReconciliation).reconcileMemberCommitted(503L, 7L);
        verify(projectAccess, never()).requireAccessibleProject(7L, 503L);
    }

    @Test
    void viewerReturnsStaleWhenLiveOwnerReconciliationChangesAuthorization() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(projectAdmin());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        when(teamReconciliation.reconcileMemberCommitted(503L, 7L)).thenReturn(
            unchangedReconciliation(),
            unchangedReconciliation(),
            ownerAlignedReconciliation()
        );
        var workspace = service.enterProject(7L, 503L);
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThatThrownBy(() -> service.authorizeViewerAsset(grant.bootstrap().handle(), grant.cookieValue()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");
    }

    @Test
    void projectAdminInitializesMissingCollaborationSpaceBeforeEntering() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(projectAdmin());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectSpaces.findByProjectId(503L))
            .thenReturn(Optional.empty(), Optional.of(activeProjectSpace()));

        var workspace = service.enterProject(7L, 503L);

        assertThat(workspace.projectId()).isEqualTo(503L);
        verify(projectSpaceInitialization).initialize(503L, 7L);
        verify(teamReconciliation, never()).reconcileMemberCommitted(503L, 7L);
    }

    @Test
    void missingSpaceForNonAdminReturnsGenericEntryFailure() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.empty());
        when(projectSpaceInitialization.initialize(503L, 7L)).thenThrow(new BusinessException(
            "COLLAB_PROJECT_ADMIN_REQUIRED",
            "只有当前项目负责人可以开通协同空间",
            org.springframework.http.HttpStatus.FORBIDDEN
        ));

        assertThatThrownBy(() -> service.enterProject(7L, 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");
    }

    @Test
    void contextRechecksActiveMembershipAndReturnsLockedProject() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(activeProjectSpace()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(activeMember());
        when(projectRoles.findActiveForMember(503L, 81L)).thenReturn(List.of(participantRole()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "TEAM",
                "READ",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            ),
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM",
                "VIEW",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(projectAuthorization.listEffectivePermissions(7L, 503L)).thenReturn(List.of(
            new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                "TEAM:VIEW:PROJECT", "查看项目通讯录", List.of("PROJECT")
            )
        ));
        when(jobs.findReadyModels(List.of(503L))).thenReturn(List.of(
            new LightweightJobRepository.ReadyModelRecord(
                503L, 88L, "asset", "C塔.ifc", "BIM_MODEL", 2048L, "V1", 33L,
                "ctower-ready", "unique", "READY", 100, true, NOW.minusSeconds(5)
            )
        ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var context = service.requireContext(503L, workspace.sessionToken());

        assertThat(context.projectId()).isEqualTo(503L);
        assertThat(context.projectName()).isEqualTo("C塔项目");
        assertThat(context.roleCode()).isEqualTo("PARTICIPANT");
        assertThat(context.roleName()).isEqualTo("项目参与人");
        assertThat(context.permissions()).containsExactlyInAnyOrder(
            "TEAM:VIEW:PROJECT",
            "BIM:VIEW:PROJECT"
        );
        assertThat(context.defaultViewerJobId()).isEqualTo(33L);
        assertThat(context.readyModels()).containsExactly(
            new CollaborationDtos.ProjectReadyModel(33L, "C塔.ifc")
        );
        assertThat(context.expiresAt()).isEqualTo(NOW.plusSeconds(1800));
    }

    @Test
    void contextSlidesAgingBoundWorkspaceAndReturnsExtendedExpiry() {
        when(boundIdentityProvider.current()).thenReturn(Optional.of(
            new BoundWorkspaceIdentityProvider.Identity(
                WEB_SESSION_ID, 7L, ACCOUNT_AUTH_VERSION, NOW.plusSeconds(3600)
            )
        ));
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of());
        workspaceSessions.upsertBound(new WorkspaceSession.New(
            new TokenDigest(codec.sha256("bound-aging")),
            WEB_SESSION_ID,
            7L,
            ACCOUNT_AUTH_VERSION,
            "COLLAB",
            503L,
            81L,
            4L,
            NOW.plusSeconds(600)
        ));

        var context = service.requireContext(503L, null);

        assertThat(context.expiresAt()).isEqualTo(NOW.plusSeconds(1800));
        assertThat(workspaceSessions.findActiveBound(
            WEB_SESSION_ID, 7L, ACCOUNT_AUTH_VERSION, 503L, NOW
        )).hasValueSatisfying(updated -> assertThat(updated.expiresAt()).isEqualTo(NOW.plusSeconds(1800)));
    }

    @Test
    void activeInternalContextUsesCentralChatPermissionsAndDropsStaleLocalChat() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "TEAM", "READ",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            ),
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "CHAT", "SEND",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(projectAuthorization.listEffectivePermissions(7L, 503L)).thenReturn(List.of(
            new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                "TEAM:VIEW:PROJECT", "查看项目通讯录", List.of("PROJECT")
            ),
            new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                "CHAT:VIEW:PROJECT", "查看项目消息", List.of("PROJECT")
            ),
            new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                "CHAT:MENTION:PROJECT", "提及项目成员", List.of("PROJECT")
            ),
            new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                "CHAT:SEND:PROJECT", "发送项目消息", List.of("SHARED")
            )
        ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var context = service.requireContext(503L, workspace.sessionToken());

        assertThat(context.permissions())
            .containsExactlyInAnyOrder(
                "TEAM:VIEW:PROJECT",
                "CHAT:VIEW:PROJECT",
                "CHAT:MENTION:PROJECT"
            )
            .doesNotContain("CHAT:SEND:PROJECT");
    }

    @Test
    void activeInternalContextProjectsCentralTeamViewWhenLocalRoleDoesNotGrantTeam() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM", "VIEW",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(projectAuthorization.listEffectivePermissions(7L, 503L)).thenReturn(List.of(
            new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                "TEAM:VIEW:PROJECT", "查看项目通讯录", List.of("PROJECT")
            )
        ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var context = service.requireContext(503L, workspace.sessionToken());

        assertThat(context.permissions())
            .containsExactlyInAnyOrder("BIM:VIEW:PROJECT", "TEAM:VIEW:PROJECT");
    }

    @Test
    void activeInternalContextDropsStaleLocalTeamImmediatelyAfterCentralTeamRevocation() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "TEAM", "VIEW",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(projectAuthorization.listEffectivePermissions(7L, 503L))
            .thenReturn(List.of(
                new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                    "TEAM:VIEW:PROJECT", "查看项目通讯录", List.of("PROJECT")
                )
            ))
            .thenReturn(List.of());
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThat(service.requireContext(503L, workspace.sessionToken()).permissions())
            .containsExactly("TEAM:VIEW:PROJECT");
        assertThat(service.requireContext(503L, workspace.sessionToken()).permissions())
            .isEmpty();
    }

    @Test
    void directoryWorkspaceValidationReturnsBoundMemberIdentityWithoutRequiringLocalTeamPermission() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of());
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var authorization = service.requireProjectDirectoryWorkspace(503L, workspace.sessionToken());

        assertThat(authorization.userId()).isEqualTo(7L);
        assertThat(authorization.memberId()).isEqualTo(81L);
        assertThat(authorization.memberType()).isEqualTo(ProjectMembership.MemberType.INTERNAL);
        assertThat(authorization.project().id()).isEqualTo(503L);
    }

    @Test
    void contextDoesNotExposeCentralChatPermissionsWhenMessagingIsDisabled() {
        messagingProperties.setEnabled(false);
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "TEAM", "READ",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            ),
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "CHAT", "VIEW",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(projectAuthorization.listEffectivePermissions(7L, 503L)).thenReturn(List.of(
            new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                "CHAT:VIEW:PROJECT", "查看项目消息", List.of("PROJECT")
            )
        ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var context = service.requireContext(503L, workspace.sessionToken());

        assertThat(context.permissions()).isEmpty();
        verify(projectAuthorization).listEffectivePermissions(7L, 503L);
    }

    @Test
    void contextRechecksCentralChatPermissionsAfterRevocation() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "TEAM", "READ",
                com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(projectAuthorization.listEffectivePermissions(7L, 503L))
            .thenReturn(List.of(
                new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                    "TEAM:VIEW:PROJECT", "查看项目通讯录", List.of("PROJECT")
                ),
                new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                    "CHAT:VIEW:PROJECT", "查看项目消息", List.of("PROJECT")
                )
            ))
            .thenReturn(List.of(
                new com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant(
                    "TEAM:VIEW:PROJECT", "查看项目通讯录", List.of("PROJECT")
                )
            ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThat(service.requireContext(503L, workspace.sessionToken()).permissions())
            .contains("CHAT:VIEW:PROJECT");
        assertThat(service.requireContext(503L, workspace.sessionToken()).permissions())
            .containsExactly("TEAM:VIEW:PROJECT");
    }

    @Test
    void workspaceSessionFailsImmediatelyWhenMemberAuthorizationVersionChanges() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(projectAdmin());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(membershipGuard.requireActive(503L, 7L))
            .thenReturn(activeMember(), activeMember(5L));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThatThrownBy(() -> service.requireContext(503L, workspace.sessionToken()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");
    }

    @Test
    void workspaceSessionIsRevokedImmediatelyWhenMembershipIsRemoved() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(membershipGuard.requireActive(503L, 7L))
            .thenReturn(activeMember())
            .thenThrow(new BusinessException(
                "COLLAB_ACTIVE_MEMBERSHIP_REQUIRED",
                "当前项目成员不存在或已失效",
                org.springframework.http.HttpStatus.NOT_FOUND
            ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var digest = new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(
            codec.sha256(workspace.sessionToken())
        );

        assertThatThrownBy(() -> service.requireContext(503L, workspace.sessionToken()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");
        assertThat(workspaceSessions.findActive(digest, NOW)).isEmpty();
    }

    @Test
    void onlyProjectAdminWorkspaceCanAuthorizeProjectInvitation() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(activeProjectSpace()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(activeMember());
        when(projectRoles.findActiveForMember(503L, 81L)).thenReturn(List.of(ownerRole()));
        when(teamWriteGuard.requireManager(7L, 503L)).thenReturn(activeMember());
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThat(service.requireProjectAdminWorkspace(503L, workspace.sessionToken()).userId()).isEqualTo(7L);
        verify(teamWriteGuard).requireManager(7L, 503L);
    }

    @Test
    void publicTeamWriteAuthorizationReturnsStaleWhenCoreOwnerAuthorityDrifts() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(projectAdmin());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findActiveForMember(503L, 81L)).thenReturn(List.of(ownerRole()));
        var workspace = service.enterProject(7L, 503L);
        when(teamWriteGuard.requireManager(7L, 503L)).thenThrow(ProjectTeamWriteGuard.staleSession());

        assertThatThrownBy(() -> service.requireProjectAdminWorkspace(503L, workspace.sessionToken()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");
    }

    @Test
    void sidLessProviderLaunchFailsClosedWithoutLookingUpUserOrProject() {
        assertThatThrownBy(() -> service.issueLaunchForVerifiedUser(
            7L, 503L, new CollaborationDtos.LaunchRequest("HOME", null)
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus().value()).isEqualTo(403))
            .extracting("code")
            .isEqualTo("FEATURE_DISABLED");
        verify(userAccounts, never()).findById(7L);
        verify(projectAccess, never()).requireAccessibleProject(7L, 503L);
    }

    @Test
    void workspaceSessionCannotBeReusedForAnotherProject() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThatThrownBy(() -> service.requireContext(999L, workspace.sessionToken()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");
    }

    @Test
    void createsTenMinuteViewerSessionBoundToWorkspaceProjectAndReadyJob() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(activeProjectSpace()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(activeMember());
        when(projectRoles.findActiveForMember(503L, 81L)).thenReturn(List.of(participantRole()));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThat(grant.bootstrap().jobId()).isEqualTo(12L);
        assertThat(grant.bootstrap().modelAccessAddress())
            .isEqualTo("/api/collaboration/viewer-assets/" + grant.bootstrap().handle() + "/model/root.glt");
        assertThat(grant.bootstrap().engineStaticBase())
            .isEqualTo("/api/collaboration/viewer-assets/" + grant.bootstrap().handle() + "/static/ThreeJsEngine");
        assertThat(grant.bootstrap().expiresAt()).isEqualTo(NOW.plusSeconds(600));
        assertThat(grant.cookieValue()).hasSizeGreaterThanOrEqualTo(43);
        assertThat(grant.cookiePath())
            .isEqualTo("/api/collaboration/viewer-assets/" + grant.bootstrap().handle() + "/");
        assertThat(viewerSessions.findActive(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(
                codec.sha256(grant.bootstrap().handle())
            ),
            NOW
        )).hasValueSatisfying(viewer -> {
            assertThat(viewer.workspaceSessionId()).isPositive();
            assertThat(viewer.memberId()).isEqualTo(81L);
            assertThat(viewer.memberAuthVersion()).isEqualTo(4L);
            assertThat(viewer.cookieDigest().value()).isNotEqualTo(grant.cookieValue());
            assertThat(codec.matchesHash(grant.cookieValue(), viewer.cookieDigest().value())).isTrue();
        });
        verify(audit).record(
            503L,
            7L,
            ProjectAuditService.Action.VIEWER_SESSION_CREATE,
            ProjectAuditService.Target.MODEL_JOB,
            12L
        );
    }

    @Test
    void viewerSessionRequiresAnExplicitBimViewPermission() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "FILE", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThatThrownBy(() -> service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_ACTION_DENIED");
    }

    @Test
    void projectResourceReadsRequireTheirExplicitModuleActionPermission() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.SHARED
            )
        ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        service.requireWorkspacePermission(503L, workspace.sessionToken(), "BIM", "VIEW");
        assertThatThrownBy(() -> service.requireWorkspacePermission(
            503L, workspace.sessionToken(), "TEAM", "VIEW"
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_ACTION_DENIED");
    }

    @Test
    void projectWideTeamDirectoryRejectsASharedOnlyPermission() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "TEAM", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.SHARED
            )
        ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThatThrownBy(() -> service.requireWorkspacePermission(
            503L,
            workspace.sessionToken(),
            "TEAM",
            "VIEW",
            com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_ACTION_DENIED");
    }

    @Test
    void contextDoesNotDiscloseReadyModelsWithoutBimViewPermission() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "FILE", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )
        ));
        when(jobs.findReadyModels(List.of(503L))).thenReturn(List.of(
            new LightweightJobRepository.ReadyModelRecord(
                503L, 88L, "asset", "不得泄露.ifc", "BIM_MODEL", 2048L, "V1", 33L,
                "ctower-ready", "unique", "READY", 100, true, NOW.minusSeconds(5)
            )
        ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var context = service.requireContext(503L, workspace.sessionToken());

        assertThat(context.defaultViewerJobId()).isNull();
        assertThat(context.readyModels()).isEmpty();
    }

    @Test
    void contextDoesNotDiscloseAllProjectModelsForSharedOnlyBimPermission() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.SHARED
            )
        ));
        when(jobs.findReadyModels(List.of(503L))).thenReturn(List.of(
            new LightweightJobRepository.ReadyModelRecord(
                503L, 88L, "asset", "不得越范围泄露.ifc", "BIM_MODEL", 2048L, "V1", 33L,
                "ctower-ready", "unique", "READY", 100, true, NOW.minusSeconds(5)
            )
        ));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var context = service.requireContext(503L, workspace.sessionToken());

        assertThat(context.defaultViewerJobId()).isNull();
        assertThat(context.readyModels()).isEmpty();
    }

    @Test
    void internalMemberWithSharedOnlyBimPermissionCannotOpenAnArbitraryProjectModel() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.SHARED
            )
        ));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThatThrownBy(() -> service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_ACTION_DENIED");
    }

    @Test
    void externalMemberCannotReceiveAProjectWideViewerSessionBeforeExplicitAssetScopeExists() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeExternalUser()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(externalMember());
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(List.of(
            new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.SHARED
            )
        ));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        assertThatThrownBy(() -> service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_EXTERNAL_RESOURCE_SCOPE_REQUIRED");
    }

    @Test
    void publicViewerHandleCannotAuthorizeWithoutItsSecretCookie() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThatThrownBy(() -> service.authorizeViewerAsset(grant.bootstrap().handle(), null))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    @Test
    void versionedViewerSessionFreezesRevisionAndRejectsChecksumDriftOnEveryAssetRequest() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        LightweightJobRecord job = readyRevisionJob(503L, 12L, 12L, 22L);
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(job));
        when(revisionSources.requireFixed(503L, 88L, 12L, 22L)).thenReturn(
            revisionSource("abc"),
            revisionSource("def")
        );
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));

        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThat(viewerSessions.findActive(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(
                codec.sha256(grant.bootstrap().handle())
            ),
            NOW
        )).hasValueSatisfying(viewer -> {
            assertThat(viewer.revisionId()).isEqualTo(12L);
            assertThat(viewer.revisionChecksum()).isEqualTo("abc");
        });
        assertThatThrownBy(() -> service.authorizeViewerAsset(
            grant.bootstrap().handle(), grant.cookieValue()
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    @Test
    void viewerAssetRechecksBimViewPermissionOnEveryRequest() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        when(projectRoles.findEffectivePermissions(503L, 81L)).thenReturn(
            List.of(new com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission(
                "BIM", "VIEW", com.zhuoyu.delivery.collaboration.membership.domain.DataScope.PROJECT
            )),
            List.of()
        );
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThatThrownBy(() -> service.authorizeViewerAsset(
            grant.bootstrap().handle(), grant.cookieValue()
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    @Test
    void viewerAuthorizationComparesLargeAuthVersionsByValue() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(activeMember(200L));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThat(service.authorizeViewerAsset(grant.bootstrap().handle(), grant.cookieValue()))
            .isEqualTo(new CollaborationApplicationService.AuthorizedViewerAsset(
                503L, 12L, "ctower-ready"
            ));
    }

    @Test
    void viewerAssetFailsImmediatelyAfterItsSourceWorkspaceIsRevoked() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );
        workspaceSessions.revoke(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(
                codec.sha256(workspace.sessionToken())
            ),
            NOW
        );

        assertThatThrownBy(() -> service.authorizeViewerAsset(
            grant.bootstrap().handle(), grant.cookieValue()
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    @Test
    void existingWorkspaceFailsImmediatelyAfterProjectSpaceIsDisabled() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(disabledProjectSpace()));

        assertThatThrownBy(() -> service.requireContext(503L, workspace.sessionToken()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");
    }

    @Test
    void viewerAssetFailsImmediatelyAfterProjectSpaceIsDisabled() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(disabledProjectSpace()));

        assertThatThrownBy(() -> service.authorizeViewerAsset(grant.bootstrap().handle(), grant.cookieValue()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    @Test
    void persistedWorkspaceAndViewerRemainUsableAfterApplicationServiceRecreation() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(activeProjectSpace()));
        when(membershipGuard.requireActive(503L, 7L)).thenReturn(activeMember());
        when(projectRoles.findActiveForMember(503L, 81L)).thenReturn(List.of(participantRole()));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );
        var restartedService = new CollaborationApplicationService(
            principalAccessor,
            projectAccess,
            projectAuthorization,
            userAccounts,
            webSessions,
            jobs,
            revisionSources,
            launchTickets,
            workspaceSessions,
            viewerSessions,
            projectSpaces,
            projectSpaceInitialization,
            teamReconciliation,
            teamWriteGuard,
            membershipGuard,
            projectRoles,
            boundIdentityProvider,
            archivedProjectReads,
            new CollaborationMessagingFeatureGate(messagingProperties),
            messagingService,
            boundWorkspaceTransactions(),
            codec,
            new CollaborationProperties(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit
        );

        assertThat(restartedService.requireContext(503L, workspace.sessionToken()).projectId()).isEqualTo(503L);
        assertThat(restartedService.authorizeViewerAsset(grant.bootstrap().handle(), grant.cookieValue()))
            .isEqualTo(new CollaborationApplicationService.AuthorizedViewerAsset(503L, 12L, "ctower-ready"));
    }

    @Test
    void rejectsModelRecordThatDoesNotBelongToRequestedProject() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(999L, 12L)));

        assertThatThrownBy(() -> service.createLaunchTicket(
            503L, new CollaborationDtos.LaunchRequest("BIM", 12L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_MODEL_SCOPE_VIOLATION");
    }

    @Test
    void viewerHandleRejectsTamperedCookieSecret() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThatThrownBy(() -> service.authorizeViewerAsset(grant.bootstrap().handle(), "tampered"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    @Test
    void viewerSessionFailsImmediatelyWhenMemberAuthorizationVersionChanges() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(projectAdmin());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(membershipGuard.requireActive(503L, 7L))
            .thenReturn(activeMember(), activeMember(), activeMember(5L));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThatThrownBy(() -> service.authorizeViewerAsset(grant.bootstrap().handle(), grant.cookieValue()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    @Test
    void viewerAssetFailsImmediatelyAfterMemberIsRemovedFromProject() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        when(membershipGuard.requireActive(503L, 7L))
            .thenReturn(activeMember(), activeMember())
            .thenThrow(new BusinessException(
                "COLLAB_ACTIVE_MEMBERSHIP_REQUIRED",
                "当前项目成员不存在或已失效",
                org.springframework.http.HttpStatus.NOT_FOUND
            ));
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThatThrownBy(() -> service.authorizeViewerAsset(grant.bootstrap().handle(), grant.cookieValue()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    @Test
    void rejectsBimLaunchWhenJobIsNotReadyAndViewerAvailable() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(new LightweightJobRecord(
            12L, 503L, 3L, 88L, "asset", "GLANDAR", 2, "ctower-ready", "unique",
            "RUNNING", 80, null, false, null, null, null, 7L, NOW.minusSeconds(30), NOW
        )));

        assertThatThrownBy(() -> service.createLaunchTicket(
            503L, new CollaborationDtos.LaunchRequest("BIM", 12L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_MODEL_NOT_READY");
    }

    @Test
    void dataHubLaunchWithoutJobReturnsPreconditionWhenProjectHasNoReadyModel() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(jobs.findReadyModels(List.of(503L))).thenReturn(List.of());

        assertThatThrownBy(() -> service.createLaunchTicket(
            503L, new CollaborationDtos.LaunchRequest("BIM", null)
        ))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(((BusinessException) error).getStatus().value()).isEqualTo(412))
            .extracting("code")
            .isEqualTo("COLLABORATION_READY_MODEL_NOT_FOUND");
    }

    @Test
    void tamperedLaunchIdCannotBeExchanged() {
        assertThatThrownBy(() -> service.exchange(new CollaborationDtos.ExchangeRequest("tampered-launch-id")))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_LAUNCH_INVALID");
    }

    @Test
    void expiredLaunchIdCannotBeExchanged() {
        String launchId = "already-expired";
        launchTickets.insert(new com.zhuoyu.delivery.collaboration.session.domain.LaunchTicket.New(
            new com.zhuoyu.delivery.collaboration.session.domain.TokenDigest(codec.sha256(launchId)),
            WEB_SESSION_ID,
            7L,
            ACCOUNT_AUTH_VERSION,
            503L,
            "HOME",
            "COLLAB",
            "/p/503/overview",
            null,
            NOW
        ));

        assertThatThrownBy(() -> service.exchange(new CollaborationDtos.ExchangeRequest(launchId)))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_LAUNCH_INVALID");
    }

    @Test
    void viewerAssetRechecksThatJobIsStillReady() {
        when(principalAccessor.requireCurrentPrincipal())
            .thenReturn(boundPrincipal());
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeUser()));
        LightweightJobRecord running = new LightweightJobRecord(
            12L, 503L, 3L, 88L, "asset", "GLANDAR", 2, "ctower-ready", "unique",
            "RUNNING", 80, null, false, null, null, null, 7L, NOW.minusSeconds(30), NOW
        );
        when(jobs.findById(503L, 12L)).thenReturn(Optional.of(readyJob(503L, 12L)), Optional.of(running));
        var launch = service.createLaunchTicket(503L, new CollaborationDtos.LaunchRequest("HOME", null));
        String launchId = launch.launchUrl().substring(launch.launchUrl().indexOf('=') + 1);
        var workspace = service.exchange(new CollaborationDtos.ExchangeRequest(launchId));
        var grant = service.createViewerSession(
            503L, workspace.sessionToken(), new CollaborationDtos.ViewerSessionRequest(12L)
        );

        assertThatThrownBy(() -> service.authorizeViewerAsset(grant.bootstrap().handle(), grant.cookieValue()))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_VIEWER_SESSION_INVALID");
    }

    private AccessibleProject project() {
        return new AccessibleProject(503L, "CTOWER", "C塔项目", "BUILDING", "ACTIVE", "张经理",
            "PROJECT_MANAGER", "项目负责人");
    }

    private AuthenticatedPrincipal boundPrincipal() {
        return new AuthenticatedPrincipal(
            7L,
            "manager",
            503L,
            ACCOUNT_AUTH_VERSION,
            WEB_SESSION_ID
        );
    }

    private AccessibleProject projectAdmin() {
        return new AccessibleProject(503L, "CTOWER", "C塔项目", "BUILDING", "ACTIVE", "张经理",
            "PROJECT_ADMIN", "项目管理员");
    }

    private LightweightJobRecord readyJob(Long projectId, Long jobId) {
        return new LightweightJobRecord(
            jobId, projectId, 3L, 88L, "asset", "GLANDAR", 2, "ctower-ready", "unique",
            "READY", 100, "http://127.0.0.1:18087/Tools/output/model/ctower-ready/root.glt", true,
            null, null, null, 7L, NOW.minusSeconds(30), NOW.minusSeconds(10)
        );
    }

    private LightweightJobRecord readyRevisionJob(
        Long projectId,
        Long jobId,
        Long revisionId,
        Long objectVersionId
    ) {
        return new LightweightJobRecord(
            jobId,
            projectId,
            3L,
            88L,
            objectVersionId,
            revisionId,
            "asset",
            "GLANDAR",
            2,
            "ctower-ready-v2",
            "unique-v2",
            "READY",
            100,
            "http://127.0.0.1:18087/Tools/output/model/ctower-ready-v2/root.glt",
            true,
            null,
            null,
            null,
            7L,
            NOW.minusSeconds(30),
            NOW.minusSeconds(10)
        );
    }

    private com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService.RevisionPreviewSource
    revisionSource(String checksum) {
        return new com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService.RevisionPreviewSource(
            503L,
            88L,
            12L,
            22L,
            32L,
            checksum,
            "application/octet-stream",
            2048L,
            NOW.minusSeconds(10)
        );
    }

    private UserAccount activeUser() {
        return new UserAccount(7L, "manager", "hash", "张经理", "ACTIVE", "13800000000", "项目部", NOW);
    }

    private void assertBoundEntryFailsWithoutSideEffects(
        CollaborationWebAuthDtos.LobbyUser lobbyUser
    ) {
        assertThatThrownBy(() -> service.enterBoundProject(lobbyUser, 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_SESSION_INVALID");
        verify(userAccounts, never()).findById(7L);
        assertNoProjectEntrySideEffects(lobbyUser);
    }

    private void assertNoProjectEntrySideEffects(
        CollaborationWebAuthDtos.LobbyUser lobbyUser
    ) {
        verify(projectAccess, never()).requireAccessibleProject(7L, 503L);
        verify(projectSpaces, never()).findByProjectId(503L);
        verify(projectSpaceInitialization, never()).initialize(503L, 7L);
        verify(teamReconciliation, never()).reconcileMember(503L, 7L);
        assertThat(workspaceSessions.findActiveBound(
            lobbyUser.webSessionId(),
            lobbyUser.userId(),
            lobbyUser.accountAuthVersion(),
            503L,
            NOW
        )).isEmpty();
    }

    private UserAccount activeExternalUser() {
        return new UserAccount(
            7L,
            "external",
            "hash",
            "外部访客",
            "ACTIVE",
            UserAccountType.COLLAB_EXTERNAL,
            "13800000000",
            null,
            NOW
        );
    }

    private ProjectTeamReconciliationService.MemberReconciliationResult unchangedReconciliation() {
        return new ProjectTeamReconciliationService.MemberReconciliationResult(
            81L,
            ProjectTeamReconciliationService.Outcome.UNCHANGED,
            false
        );
    }

    private ProjectTeamReconciliationService.MemberReconciliationResult ownerAlignedReconciliation() {
        return new ProjectTeamReconciliationService.MemberReconciliationResult(
            81L,
            ProjectTeamReconciliationService.Outcome.OWNER_ALIGNED,
            true
        );
    }

    private com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace activeProjectSpace() {
        return new com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace(
            31L,
            503L,
            com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace.Status.ACTIVE,
            7L,
            NOW.minusSeconds(60)
        );
    }

    private com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace disabledProjectSpace() {
        return new com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace(
            31L,
            503L,
            com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace.Status.DISABLED,
            7L,
            NOW.minusSeconds(60)
        );
    }

    private com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership activeMember() {
        return activeMember(4L);
    }

    private com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership activeMember(long authVersion) {
        return new com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership(
            81L,
            503L,
            7L,
            null,
            com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType.INTERNAL,
            com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.Status.ACTIVE,
            authVersion,
            7L,
            NOW.minusSeconds(60)
        );
    }

    private com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership externalMember() {
        return new com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership(
            81L,
            503L,
            7L,
            null,
            com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType.EXTERNAL,
            com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.Status.ACTIVE,
            4L,
            7L,
            NOW.minusSeconds(60)
        );
    }

    private com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole participantRole() {
        return com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole.system(
            42L,
            503L,
            com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode.PARTICIPANT
        );
    }

    private ArchivedProjectReadRepository.ArchivedMessageWorkspace archivedMessageWorkspace() {
        return new ArchivedProjectReadRepository.ArchivedMessageWorkspace(
            503L,
            "CTOWER",
            "C塔项目",
            81L,
            4L,
            42L,
            "PARTICIPANT",
            "参与人",
            null,
            "SYSTEM"
        );
    }

    private CollaborationBoundWorkspaceTransactionService boundWorkspaceTransactions() {
        return new CollaborationBoundWorkspaceTransactionService(
            webSessions,
            userAccounts,
            projectSpaces,
            projectAccess,
            projectMemberships,
            projectRoles,
            workspaceSessions,
            archivedProjectReads,
            new CollaborationMessagingFeatureGate(messagingProperties),
            codec,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    private com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole ownerRole() {
        return com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole.system(
            41L,
            503L,
            com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode.PROJECT_OWNER
        );
    }

    private int launchTicketCount() {
        Integer count = jdbcTemplate.getJdbcTemplate().queryForObject(
            "SELECT COUNT(*) FROM collab_launch_tickets",
            Integer.class
        );
        return count == null ? 0 : count;
    }

    private static void createSessionTables(NamedParameterJdbcTemplate jdbcTemplate) {
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_launch_tickets (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                token_hash VARCHAR(43) NOT NULL UNIQUE,
                web_session_id VARCHAR(43) NULL,
                user_id BIGINT NOT NULL,
                account_auth_version BIGINT NULL,
                project_id BIGINT NOT NULL,
                target VARCHAR(32) NOT NULL,
                audience VARCHAR(32) NULL,
                target_path VARCHAR(512) NOT NULL,
                job_id BIGINT NULL,
                status VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
                expires_at TIMESTAMP NOT NULL,
                consumed_at TIMESTAMP NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_workspace_sessions (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                token_hash VARCHAR(43) NOT NULL UNIQUE,
                web_session_id VARCHAR(43) NULL,
                user_id BIGINT NOT NULL,
                account_auth_version BIGINT NULL,
                audience VARCHAR(32) NULL,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                member_auth_version BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                expires_at TIMESTAMP NOT NULL,
                revoked_at TIMESTAMP NULL,
                UNIQUE (web_session_id, project_id)
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_viewer_sessions (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                handle_hash VARCHAR(43) NOT NULL UNIQUE,
                cookie_hash VARCHAR(43) NOT NULL,
                workspace_session_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                member_auth_version BIGINT NOT NULL,
                job_id BIGINT NOT NULL,
                revision_id BIGINT NULL,
                revision_checksum VARCHAR(128) NULL,
                lightweight_name VARCHAR(255) NOT NULL,
                status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                expires_at TIMESTAMP NOT NULL,
                revoked_at TIMESTAMP NULL
            )
            """);
    }
}
