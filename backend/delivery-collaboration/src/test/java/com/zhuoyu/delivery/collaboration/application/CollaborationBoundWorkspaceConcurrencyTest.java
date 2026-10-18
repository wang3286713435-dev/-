package com.zhuoyu.delivery.collaboration.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.security.CollaborationMessagingFeatureGate;
import com.zhuoyu.delivery.collaboration.session.repository.ArchivedProjectReadRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos;
import com.zhuoyu.delivery.core.auth.repository.JdbcWebSessionStore;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

@SpringJUnitConfig(CollaborationBoundWorkspaceConcurrencyTest.Config.class)
class CollaborationBoundWorkspaceConcurrencyTest {

    private static final Instant NOW = Instant.parse("2026-07-28T06:00:00Z");
    private static final String SID = "sid-concurrent-logout";

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @Autowired
    private CollaborationBoundWorkspaceTransactionService service;

    @Autowired
    private ProjectSpaceRepository projectSpaces;

    @Autowired
    private ProjectAccessApplicationService projectAccess;

    @Autowired
    private UserAccountRepository users;

    @Autowired
    private ProjectMembershipRepository memberships;

    @Autowired
    private ProjectRoleRepository roles;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final java.util.concurrent.ExecutorService executor = Executors.newFixedThreadPool(2);

    @BeforeEach
    void setUp() {
        reset(projectSpaces, projectAccess, users, memberships, roles);
        jdbc.getJdbcTemplate().execute("DROP TABLE IF EXISTS collab_workspace_sessions");
        jdbc.getJdbcTemplate().execute("DROP TABLE IF EXISTS core_user_web_sessions");
        jdbc.getJdbcTemplate().execute("DROP TABLE IF EXISTS core_users");
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_users (
                id BIGINT PRIMARY KEY,
                auth_version BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL,
                deleted TINYINT NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_user_web_sessions (
                session_id VARCHAR(64) PRIMARY KEY,
                user_id BIGINT NOT NULL,
                account_auth_version BIGINT NOT NULL,
                refresh_token_hash VARCHAR(128) NULL,
                status VARCHAR(16) NOT NULL,
                expires_at TIMESTAMP NOT NULL,
                last_seen_at TIMESTAMP NULL,
                updated_at TIMESTAMP NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_workspace_sessions (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                token_hash VARCHAR(43) NOT NULL UNIQUE,
                web_session_id VARCHAR(64) NULL,
                user_id BIGINT NOT NULL,
                account_auth_version BIGINT NULL,
                audience VARCHAR(32) NULL,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                member_auth_version BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                expires_at TIMESTAMP NOT NULL,
                revoked_at TIMESTAMP NULL,
                UNIQUE (web_session_id, audience, project_id)
            )
            """);
        jdbc.update(
            "INSERT INTO core_users (id, auth_version, status, deleted) VALUES (7, 4, 'ACTIVE', 0)",
            Map.of()
        );
        jdbc.update("""
            INSERT INTO core_user_web_sessions (
                session_id, user_id, account_auth_version, refresh_token_hash,
                status, expires_at, last_seen_at, updated_at
            ) VALUES (
                :sessionId, 7, 4, 'hash', 'ACTIVE', :expiresAt, NULL, NULL
            )
            """, new MapSqlParameterSource()
            .addValue("sessionId", SID)
            .addValue("expiresAt", Timestamp.from(NOW.plusSeconds(3600))));

        when(users.findById(7L)).thenReturn(Optional.of(new UserAccount(
            7L, "employee", "hash", "员工", "ACTIVE",
            UserAccountType.COMPANY, null, null, null, 4L
        )));
        when(projectSpaces.findByProjectId(503L)).thenReturn(Optional.of(
            new ProjectSpace(1L, 503L, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        when(memberships.findInternalByProjectAndUserForUpdate(503L, 7L))
            .thenReturn(Optional.of(new ProjectMembership(
                81L, 503L, 7L, null, ProjectMembership.MemberType.INTERNAL,
                ProjectMembership.Status.ACTIVE, 9L, null, NOW
            )));
        when(roles.findActiveForMemberForUpdate(503L, 81L)).thenReturn(List.of(
            new ProjectRole(
                41L, 503L, "PARTICIPANT", "参与人", null,
                ProjectRole.Type.SYSTEM, ProjectRole.Status.ACTIVE
            )
        ));
    }

    @AfterEach
    void shutDownExecutor() {
        executor.shutdownNow();
    }

    @Test
    void concurrentLogoutCannotLeaveALateActiveWorkspace() throws Exception {
        CountDownLatch entryOwnsRootSession = new CountDownLatch(1);
        CountDownLatch allowEntryToFinish = new CountDownLatch(1);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenAnswer(ignored -> {
            entryOwnsRootSession.countDown();
            assertThat(allowEntryToFinish.await(5, TimeUnit.SECONDS)).isTrue();
            return new AccessibleProject(
                503L, "CT", "C塔", null, "ACTIVE", null, "PARTICIPANT", "参与人"
            );
        });
        var command = new CollaborationBoundWorkspaceTransactionService.EntryCommand(
            new CollaborationWebAuthDtos.LobbyUser(
                7L, UserAccountType.COMPANY, SID, 4L, NOW.plusSeconds(3600)
            ),
            503L,
            "/p/503/overview",
            false
        );

        var entry = executor.submit(() -> service.enterPrepared(command));
        assertThat(entryOwnsRootSession.await(5, TimeUnit.SECONDS)).isTrue();

        CountDownLatch logoutStarted = new CountDownLatch(1);
        var logout = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(
            ignored -> {
                logoutStarted.countDown();
                jdbc.queryForObject("""
                    SELECT session_id
                    FROM core_user_web_sessions
                    WHERE session_id = :sessionId
                    FOR UPDATE
                    """, Map.of("sessionId", SID), String.class);
                jdbc.update("""
                    UPDATE collab_workspace_sessions
                    SET status = 'REVOKED', revoked_at = :now
                    WHERE web_session_id = :sessionId AND status = 'ACTIVE'
                    """, new MapSqlParameterSource()
                    .addValue("sessionId", SID)
                    .addValue("now", Timestamp.from(NOW.plusSeconds(1))));
                jdbc.update("""
                    UPDATE core_user_web_sessions
                    SET status = 'REVOKED', updated_at = :now
                    WHERE session_id = :sessionId AND status = 'ACTIVE'
                    """, new MapSqlParameterSource()
                    .addValue("sessionId", SID)
                    .addValue("now", Timestamp.from(NOW.plusSeconds(1))));
            }
        ));
        assertThat(logoutStarted.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(100);
        assertThat(logout).isNotDone();

        allowEntryToFinish.countDown();
        assertThat(entry.get(5, TimeUnit.SECONDS).projectId()).isEqualTo(503L);
        logout.get(5, TimeUnit.SECONDS);

        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM collab_workspace_sessions
            WHERE web_session_id = :sessionId AND status = 'ACTIVE'
            """, Map.of("sessionId", SID), Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT status FROM core_user_web_sessions WHERE session_id = :sessionId
            """, Map.of("sessionId", SID), String.class)).isEqualTo("REVOKED");
    }

    @Test
    void atomicEntryRequiresAndReusesTheCallersTransactionProxy() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(
            new AccessibleProject(
                503L, "CT", "C塔", null, "ACTIVE", null, "PARTICIPANT", "参与人"
            )
        );
        var command = new CollaborationBoundWorkspaceTransactionService.EntryCommand(
            new CollaborationWebAuthDtos.LobbyUser(
                7L, UserAccountType.COMPANY, SID, 4L, NOW.plusSeconds(3600)
            ),
            503L,
            "/p/503/overview",
            false
        );

        assertThatThrownBy(() -> service.enterAtomically(command))
            .isInstanceOf(IllegalTransactionStateException.class);

        var result = new TransactionTemplate(transactionManager).execute(
            ignored -> service.enterAtomically(command)
        );

        assertThat(result).isNotNull();
        assertThat(result.projectId()).isEqualTo(503L);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM collab_workspace_sessions
            WHERE web_session_id = :sessionId AND status = 'ACTIVE'
            """, Map.of("sessionId", SID), Integer.class)).isEqualTo(1);
    }

    @Configuration
    @EnableTransactionManagement
    static class Config {

        @Bean
        DataSource dataSource() {
            DriverManagerDataSource delegate = new DriverManagerDataSource(
                "jdbc:h2:mem:bound-workspace-concurrency;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                ""
            );
            return new AbstractDataSource() {
                @Override
                public Connection getConnection() throws SQLException {
                    return compatible(delegate.getConnection());
                }

                @Override
                public Connection getConnection(String username, String password) throws SQLException {
                    return compatible(delegate.getConnection(username, password));
                }
            };
        }

        @Bean
        NamedParameterJdbcTemplate jdbc(DataSource dataSource) {
            return new NamedParameterJdbcTemplate(dataSource);
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        WebSessionStore webSessions(NamedParameterJdbcTemplate jdbc) {
            return new JdbcWebSessionStore(jdbc);
        }

        @Bean
        JdbcWorkspaceSessionRepository workspaceSessions(NamedParameterJdbcTemplate jdbc) {
            return new JdbcWorkspaceSessionRepository(jdbc);
        }

        @Bean
        UserAccountRepository users() {
            return mock(UserAccountRepository.class);
        }

        @Bean
        ProjectSpaceRepository projectSpaces() {
            return mock(ProjectSpaceRepository.class);
        }

        @Bean
        ProjectAccessApplicationService projectAccess() {
            return mock(ProjectAccessApplicationService.class);
        }

        @Bean
        ProjectMembershipRepository memberships() {
            return mock(ProjectMembershipRepository.class);
        }

        @Bean
        ProjectRoleRepository roles() {
            return mock(ProjectRoleRepository.class);
        }

        @Bean
        ArchivedProjectReadRepository archived() {
            return mock(ArchivedProjectReadRepository.class);
        }

        @Bean
        CollaborationMessagingFeatureGate messagingFeatureGate() {
            var properties = new CollaborationMessagingProperties();
            properties.setEnabled(true);
            return new CollaborationMessagingFeatureGate(properties);
        }

        @Bean
        CollaborationTokenCodec tokenCodec() {
            return new CollaborationTokenCodec();
        }

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        CollaborationBoundWorkspaceTransactionService service(
            WebSessionStore webSessions,
            UserAccountRepository users,
            ProjectSpaceRepository projectSpaces,
            ProjectAccessApplicationService projectAccess,
            ProjectMembershipRepository memberships,
            ProjectRoleRepository roles,
            JdbcWorkspaceSessionRepository workspaceSessions,
            ArchivedProjectReadRepository archived,
            CollaborationMessagingFeatureGate messagingFeatureGate,
            CollaborationTokenCodec tokenCodec,
            Clock clock
        ) {
            return new CollaborationBoundWorkspaceTransactionService(
                webSessions,
                users,
                projectSpaces,
                projectAccess,
                memberships,
                roles,
                workspaceSessions,
                archived,
                messagingFeatureGate,
                tokenCodec,
                clock
            );
        }
    }

    private static Connection compatible(Connection delegate) {
        return (Connection) Proxy.newProxyInstance(
            CollaborationBoundWorkspaceConcurrencyTest.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (proxy, method, arguments) -> {
                Object[] adapted = arguments == null ? null : arguments.clone();
                if ("prepareStatement".equals(method.getName())
                    && adapted != null
                    && adapted.length > 0
                    && adapted[0] instanceof String sql) {
                    adapted[0] = sql.replaceFirst("(?i)FOR\\s+SHARE\\s*$", "FOR UPDATE");
                }
                try {
                    return method.invoke(delegate, adapted);
                } catch (InvocationTargetException exception) {
                    throw exception.getCause();
                }
            }
        );
    }
}
