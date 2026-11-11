package com.zhuoyu.delivery.collaboration.membership.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationBoundWorkspaceTransactionService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.assetaccess.repository.JdbcAssetAccessSessionRepository;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService;
import com.zhuoyu.delivery.collaboration.project.application.CoreProjectRoleMapper;
import com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationService;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.JdbcProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.ProjectSessionInvalidationService;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLaunchTicketRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcViewerSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.ArchivedProjectReadRepository;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;

@SpringJUnitConfig(ProjectTeamCommittedReconciliationTransactionTest.Config.class)
class ProjectTeamCommittedReconciliationTransactionTest {

    private static final Instant NOW = Instant.parse("2026-07-17T00:00:00Z");

    @Autowired
    private NamedParameterJdbcTemplate jdbcTemplate;

    @Autowired
    private CoreProjectMembershipSource coreMemberships;

    @Autowired
    private UserAccountRepository userAccounts;

    @Autowired
    private ProjectAccessApplicationService projectAccess;

    @Autowired
    private TransactionalGuardCaller guardCaller;

    @Autowired
    private CollaborationApplicationService collaborationService;

    @Autowired
    private CollaborationTokenCodec tokenCodec;

    @BeforeEach
    void setUp() {
        reset(coreMemberships, userAccounts, projectAccess);
        createSchema();
        seedOldOwnerAndSessions();
        when(coreMemberships.lockActiveProjectMembersInOrder(503L, List.of(7L)))
            .thenReturn(List.of(new CoreProjectMembershipSource.CoreProjectMemberRole(
                7L,
                "DELIVERY_ENGINEER"
            )));
        when(userAccounts.findById(7L)).thenReturn(Optional.of(activeCompanyUser()));
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(accessibleProject());
    }

    @Test
    void staleGuardInsideAnOuterWriteTransactionStillCommitsAlignmentAndSessionRevocation() {
        assertThatThrownBy(() -> guardCaller.requireManager())
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");

        assertCommittedOwnerAlignmentAndSessionRevocation();
    }

    @Test
    void staleViewerCreationRollbackDoesNotRollbackCommittedAlignmentAndSessionRevocation() {
        assertThatThrownBy(() -> collaborationService.createViewerSession(
            503L,
            "workspace-token",
            new CollaborationDtos.ViewerSessionRequest(12L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_SESSION_STALE");

        assertCommittedOwnerAlignmentAndSessionRevocation();
    }

    private void assertCommittedOwnerAlignmentAndSessionRevocation() {
        assertThat(jdbcTemplate.getJdbcTemplate().queryForObject(
            "SELECT auth_version FROM collab_project_members WHERE id = 81",
            Long.class
        )).isEqualTo(5L);
        assertThat(jdbcTemplate.getJdbcTemplate().queryForList("""
            SELECT r.code
            FROM collab_member_roles mr
            JOIN collab_roles r ON r.id = mr.role_id AND r.project_id = mr.project_id
            WHERE mr.project_id = 503 AND mr.member_id = 81
            ORDER BY r.code
            """, String.class)).containsExactly("PARTICIPANT");
        assertThat(jdbcTemplate.getJdbcTemplate().queryForObject(
            "SELECT status FROM collab_workspace_sessions WHERE id = 1",
            String.class
        )).isEqualTo("REVOKED");
        assertThat(jdbcTemplate.getJdbcTemplate().queryForObject(
            "SELECT status FROM collab_viewer_sessions WHERE id = 1",
            String.class
        )).isEqualTo("REVOKED");
    }

    private void createSchema() {
        jdbcTemplate.getJdbcTemplate().execute("DROP ALL OBJECTS");
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_project_spaces (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL UNIQUE,
                status VARCHAR(16) NOT NULL,
                initialized_by BIGINT NOT NULL,
                initialized_at TIMESTAMP NOT NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_project_members (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                unit_id BIGINT NULL,
                member_type VARCHAR(16) NOT NULL,
                status VARCHAR(16) NOT NULL,
                auth_version BIGINT NOT NULL,
                messaging_episode BIGINT NOT NULL DEFAULT 1,
                messaging_episode_started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
                messaging_episode_auth_version BIGINT NOT NULL DEFAULT 1,
                invited_by BIGINT NULL,
                joined_at TIMESTAMP NOT NULL,
                disabled_at TIMESTAMP NULL,
                UNIQUE(project_id, user_id)
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_roles (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(128) NOT NULL,
                description VARCHAR(512) NULL,
                role_type VARCHAR(16) NOT NULL,
                status VARCHAR(16) NOT NULL,
                created_by BIGINT NULL,
                UNIQUE(project_id, code)
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_member_roles (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                assigned_by BIGINT NOT NULL,
                UNIQUE(project_id, member_id, role_id)
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_role_permissions (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                module_code VARCHAR(64) NOT NULL,
                action_code VARCHAR(64) NOT NULL,
                data_scope VARCHAR(32) NOT NULL,
                created_by BIGINT NULL,
                UNIQUE(project_id, role_id, module_code, action_code, data_scope)
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_launch_tickets (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                token_hash VARCHAR(43) NOT NULL UNIQUE,
                user_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL,
                target VARCHAR(32) NOT NULL,
                target_path VARCHAR(512) NOT NULL,
                job_id BIGINT NULL,
                status VARCHAR(16) NOT NULL,
                expires_at TIMESTAMP NOT NULL,
                consumed_at TIMESTAMP NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_workspace_sessions (
                id BIGINT PRIMARY KEY,
                token_hash VARCHAR(43) NOT NULL UNIQUE,
                web_session_id VARCHAR(64) NULL,
                user_id BIGINT NOT NULL,
                account_auth_version BIGINT NULL,
                audience VARCHAR(32) NULL,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                member_auth_version BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL,
                expires_at TIMESTAMP NOT NULL,
                revoked_at TIMESTAMP NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_viewer_sessions (
                id BIGINT PRIMARY KEY,
                handle_hash VARCHAR(43) NOT NULL UNIQUE,
                cookie_hash VARCHAR(43) NOT NULL,
                workspace_session_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                member_auth_version BIGINT NOT NULL,
                job_id BIGINT NOT NULL,
                lightweight_name VARCHAR(255) NOT NULL,
                status VARCHAR(16) NOT NULL,
                expires_at TIMESTAMP NOT NULL,
                revoked_at TIMESTAMP NULL
            )
            """);
    }

    private void seedOldOwnerAndSessions() {
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_project_spaces VALUES (?, ?, ?, ?, ?)",
            31L, 503L, "ACTIVE", 7L, java.sql.Timestamp.from(NOW.minusSeconds(3600))
        );
        jdbcTemplate.getJdbcTemplate().update(
            """
            INSERT INTO collab_project_members (
                id, project_id, user_id, unit_id, member_type, status,
                auth_version, invited_by, joined_at, disabled_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            81L, 503L, 7L, null, "INTERNAL", "ACTIVE", 4L, 7L,
            java.sql.Timestamp.from(NOW.minusSeconds(3600)), null
        );
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_roles VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            41L, 503L, "PROJECT_OWNER", "项目负责人", null, "SYSTEM", "ACTIVE", 7L
        );
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_roles VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            42L, 503L, "PARTICIPANT", "项目参与人", null, "SYSTEM", "ACTIVE", 7L
        );
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_member_roles(project_id, member_id, role_id, assigned_by) VALUES (?, ?, ?, ?)",
            503L, 81L, 41L, 7L
        );
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_role_permissions(project_id, role_id, module_code, action_code, data_scope) VALUES (?, ?, ?, ?, ?)",
            503L, 41L, "TEAM", "MANAGE", "PROJECT"
        );
        jdbcTemplate.getJdbcTemplate().update("""
            INSERT INTO collab_workspace_sessions (
                id, token_hash, user_id, project_id, member_id, member_auth_version,
                status, expires_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """,
            1L, tokenCodec.sha256("workspace-token"), 7L, 503L, 81L, 4L,
            "ACTIVE", java.sql.Timestamp.from(NOW.plusSeconds(3600))
        );
        jdbcTemplate.getJdbcTemplate().update("""
            INSERT INTO collab_viewer_sessions (
                id, handle_hash, cookie_hash, workspace_session_id, user_id,
                project_id, member_id, member_auth_version, job_id,
                lightweight_name, status, expires_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            1L, tokenCodec.sha256("viewer-handle"), tokenCodec.sha256("viewer-cookie"),
            1L, 7L, 503L, 81L, 4L, 12L, "ready-model", "ACTIVE",
            java.sql.Timestamp.from(NOW.plusSeconds(3600))
        );
    }

    private UserAccount activeCompanyUser() {
        return new UserAccount(
            7L, "manager", "hash", "项目负责人", "ACTIVE", UserAccountType.COMPANY,
            "13800000000", "项目部", NOW
        );
    }

    private AccessibleProject accessibleProject() {
        return new AccessibleProject(
            503L, "P-A", "甲项目", "BUILDING", "ACTIVE", "项目负责人",
            "DELIVERY_ENGINEER", "交付工程师"
        );
    }

    @Configuration
    @EnableTransactionManagement
    static class Config {

        @Bean
        SimpleProjectPermissions simplePermissions() {
            return new SimpleProjectPermissions(mock(com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway.class));
        }

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                ""
            );
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        NamedParameterJdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new NamedParameterJdbcTemplate(dataSource);
        }

        @Bean
        ProjectSpaceRepository projectSpaces(NamedParameterJdbcTemplate jdbcTemplate) {
            return new JdbcProjectSpaceRepository(jdbcTemplate);
        }

        @Bean
        ProjectMembershipRepository memberships(NamedParameterJdbcTemplate jdbcTemplate) {
            return new JdbcProjectMembershipRepository(jdbcTemplate);
        }

        @Bean
        ProjectRoleRepository roles(NamedParameterJdbcTemplate jdbcTemplate) {
            return new JdbcProjectRoleRepository(jdbcTemplate);
        }

        @Bean
        JdbcLaunchTicketRepository launchTickets(NamedParameterJdbcTemplate jdbcTemplate) {
            return new JdbcLaunchTicketRepository(jdbcTemplate);
        }

        @Bean
        JdbcWorkspaceSessionRepository workspaceSessions(NamedParameterJdbcTemplate jdbcTemplate) {
            return new JdbcWorkspaceSessionRepository(jdbcTemplate);
        }

        @Bean
        JdbcViewerSessionRepository viewerSessions(NamedParameterJdbcTemplate jdbcTemplate) {
            return new JdbcViewerSessionRepository(jdbcTemplate);
        }

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        CoreProjectMembershipSource coreMemberships() {
            return mock(CoreProjectMembershipSource.class);
        }

        @Bean
        ProjectAuditService audit() {
            return mock(ProjectAuditService.class);
        }

        @Bean
        ProjectSessionInvalidationService sessionInvalidation(
            JdbcWorkspaceSessionRepository workspaceSessions,
            JdbcViewerSessionRepository viewerSessions,
            JdbcAssetAccessSessionRepository assetSessions,
            Clock clock
        ) {
            return new ProjectSessionInvalidationService(
                workspaceSessions,
                viewerSessions,
                assetSessions,
                clock
            );
        }

        @Bean
        JdbcAssetAccessSessionRepository assetSessions() {
            return mock(JdbcAssetAccessSessionRepository.class);
        }

        @Bean
        ProjectTeamReconciliationService reconciliation(
            ProjectSpaceRepository projectSpaces,
            CoreProjectMembershipSource coreMemberships,
            ProjectMembershipRepository memberships,
            ProjectRoleRepository roles,
            ProjectAuditService audit,
            ProjectSessionInvalidationService sessionInvalidation
        ) {
            return new ProjectTeamReconciliationService(
                projectSpaces,
                coreMemberships,
                memberships,
                roles,
                new CoreProjectRoleMapper(),
                audit,
                sessionInvalidation
            );
        }

        @Bean
        ProjectTeamWriteGuard teamWriteGuard(
            ProjectSpaceRepository projectSpaces,
            ProjectMembershipRepository memberships,
            ProjectRoleRepository roles,
            CoreProjectMembershipSource coreMemberships,
            ProjectTeamReconciliationService reconciliation,
            PlatformTransactionManager transactionManager
        ) {
            return new ProjectTeamWriteGuard(
                projectSpaces,
                memberships,
                roles,
                coreMemberships,
                reconciliation,
                transactionManager
            );
        }

        @Bean
        ProjectMembershipGuard membershipGuard(ProjectMembershipRepository memberships) {
            return new ProjectMembershipGuard(memberships);
        }

        @Bean
        UserAccountRepository userAccounts() {
            return mock(UserAccountRepository.class);
        }

        @Bean
        ProjectAccessApplicationService projectAccess() {
            return mock(ProjectAccessApplicationService.class);
        }

        @Bean
        ProjectAuthorizationApplicationService projectAuthorization() {
            return mock(ProjectAuthorizationApplicationService.class);
        }

        @Bean
        SecurityPrincipalAccessor principalAccessor() {
            return mock(SecurityPrincipalAccessor.class);
        }

        @Bean
        LightweightJobRepository jobs() {
            return mock(LightweightJobRepository.class);
        }

        @Bean
        RevisionPreviewSourceService revisionSources() {
            return mock(RevisionPreviewSourceService.class);
        }

        @Bean
        ProjectSpaceInitializationService projectSpaceInitialization() {
            return mock(ProjectSpaceInitializationService.class);
        }

        @Bean
        CollaborationTokenCodec tokenCodec() {
            return new CollaborationTokenCodec();
        }

        @Bean
        ArchivedProjectReadRepository archivedProjectReadRepository() {
            return mock(ArchivedProjectReadRepository.class);
        }

        @Bean
        CollaborationMessagingFeatureGate messagingFeatureGate() {
            CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
            properties.setEnabled(true);
            return new CollaborationMessagingFeatureGate(properties);
        }

        @Bean
        CollaborationApplicationService collaborationService(
            SecurityPrincipalAccessor principalAccessor,
            ProjectAccessApplicationService projectAccess,
            ProjectAuthorizationApplicationService projectAuthorization,
            UserAccountRepository userAccounts,
            WebSessionStore webSessions,
            LightweightJobRepository jobs,
            RevisionPreviewSourceService revisionSources,
            JdbcLaunchTicketRepository launchTickets,
            JdbcWorkspaceSessionRepository workspaceSessions,
            JdbcViewerSessionRepository viewerSessions,
            ProjectSpaceRepository projectSpaces,
            ProjectSpaceInitializationService projectSpaceInitialization,
            ProjectTeamReconciliationService reconciliation,
            ProjectTeamWriteGuard teamWriteGuard,
            ProjectMembershipGuard membershipGuard,
            ProjectRoleRepository roles,
            BoundWorkspaceIdentityProvider boundIdentityProvider,
            ArchivedProjectReadRepository archivedProjectReads,
            CollaborationMessagingFeatureGate messagingFeatureGate,
            CollaborationMessagingService messagingService,
            CollaborationBoundWorkspaceTransactionService boundWorkspaceTransactions,
            CollaborationTokenCodec tokenCodec,
            Clock clock,
            ProjectAuditService audit
        ) {
            return new CollaborationApplicationService(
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
                reconciliation,
                teamWriteGuard,
                membershipGuard,
                roles,
                boundIdentityProvider,
                archivedProjectReads,
                messagingFeatureGate,
                messagingService,
                boundWorkspaceTransactions,
                tokenCodec,
                new CollaborationProperties(),
                clock,
                audit
            );
        }

        @Bean
        CollaborationMessagingService messagingService() {
            return mock(CollaborationMessagingService.class);
        }

        @Bean
        CollaborationBoundWorkspaceTransactionService boundWorkspaceTransactions(
            WebSessionStore webSessions,
            UserAccountRepository userAccounts,
            ProjectSpaceRepository projectSpaces,
            ProjectAccessApplicationService projectAccess,
            ProjectMembershipRepository memberships,
            ProjectRoleRepository roles,
            JdbcWorkspaceSessionRepository workspaceSessions,
            ArchivedProjectReadRepository archivedProjectReads,
            CollaborationMessagingFeatureGate messagingFeatureGate,
            CollaborationTokenCodec tokenCodec,
            Clock clock
        ) {
            return new CollaborationBoundWorkspaceTransactionService(
                webSessions,
                userAccounts,
                projectSpaces,
                projectAccess,
                memberships,
                roles,
                workspaceSessions,
                archivedProjectReads,
                messagingFeatureGate,
                tokenCodec,
                clock
            );
        }

        @Bean
        BoundWorkspaceIdentityProvider boundWorkspaceIdentityProvider() {
            return () -> java.util.Optional.empty();
        }

        @Bean
        WebSessionStore webSessions() {
            return mock(WebSessionStore.class);
        }

        @Bean
        TransactionalGuardCaller guardCaller(ProjectTeamWriteGuard guard) {
            return new TransactionalGuardCaller(guard);
        }
    }

    static class TransactionalGuardCaller {

        private final ProjectTeamWriteGuard guard;

        TransactionalGuardCaller(ProjectTeamWriteGuard guard) {
            this.guard = guard;
        }

        @Transactional
        public void requireManager() {
            guard.requireManager(7L, 503L);
        }
    }
}
