package com.zhuoyu.delivery.app;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.security.csrf.CsrfNonceService;
import com.zhuoyu.delivery.collaboration.security.csrf.JdbcCsrfNonceRepository;
import com.zhuoyu.delivery.collaboration.session.domain.LaunchTicket;
import com.zhuoyu.delivery.collaboration.session.domain.LobbySession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import com.zhuoyu.delivery.collaboration.session.domain.WorkspaceSession;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLaunchTicketRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcLobbySessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationLaunchExchangeService;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.repository.JdbcUnifiedSessionRevocationRepository;
import com.zhuoyu.delivery.core.auth.repository.JdbcWebSessionStore;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "COLLAB_SESSION_TEST_URL", matches = ".+")
class UnifiedSessionRevocationMysqlIntegrationTest {

    private NamedParameterJdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private DataSourceTransactionManager transactionManager;
    private JdbcUnifiedSessionRevocationRepository revocations;
    private JdbcWebSessionStore webSessions;
    private JdbcLobbySessionRepository lobbySessions;
    private JdbcWorkspaceSessionRepository workspaceSessions;
    private Fixture fixture;

    @BeforeEach
    void setUp() {
        String url = requiredEnvironment("COLLAB_SESSION_TEST_URL");
        String username = requiredEnvironment("COLLAB_SESSION_TEST_USERNAME");
        String password = requiredEnvironment("COLLAB_SESSION_TEST_PASSWORD");
        Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();

        var dataSource = new DriverManagerDataSource(url, username, password);
        jdbc = new NamedParameterJdbcTemplate(dataSource);
        transactionManager = new DataSourceTransactionManager(dataSource);
        transaction = new TransactionTemplate(transactionManager);
        revocations = new JdbcUnifiedSessionRevocationRepository(jdbc);
        webSessions = new JdbcWebSessionStore(jdbc, revocations);
        lobbySessions = new JdbcLobbySessionRepository(jdbc);
        workspaceSessions = new JdbcWorkspaceSessionRepository(jdbc);
        fixture = Fixture.create(jdbc);
    }

    @AfterEach
    void cleanUp() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    void refreshAndCurrentLogoutSerializeWithoutLeavingAnActiveRootSession()
        throws Exception {
        for (int iteration = 0; iteration < 8; iteration += 1) {
            String sessionId = token();
            String oldRefresh = token();
            webSessions.create(activeWebSession(sessionId, oldRefresh));
            var start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var refresh = executor.submit(() -> {
                    await(start);
                    return inTransaction(() -> webSessions.rotateRefreshToken(
                        sessionId,
                        oldRefresh,
                        token(),
                        Instant.now().plus(1, ChronoUnit.DAYS),
                        Instant.now()
                    ));
                });
                var logout = executor.submit(() -> {
                    await(start);
                    return inTransaction(() -> webSessions.revokeCurrent(
                        sessionId,
                        fixture.userId(),
                        Instant.now(),
                        "integration logout"
                    ));
                });
                start.countDown();
                refresh.get(5, SECONDS);
                assertThat(logout.get(5, SECONDS)).isTrue();
            }
            assertRootRevoked(sessionId);
        }
    }

    @Test
    void currentLogoutCannotMissAChildCreatedByAnInFlightLaunchExchange()
        throws Exception {
        String sessionId = token();
        webSessions.create(activeWebSession(sessionId, token()));
        var rootClaimed = new CountDownLatch(1);
        var releaseLaunch = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var launch = executor.submit(() -> inTransaction(() -> {
                assertThat(webSessions.claimIfActive(
                    sessionId,
                    fixture.userId(),
                    1L,
                    Instant.now()
                )).isTrue();
                rootClaimed.countDown();
                await(releaseLaunch);
                insertBoundChildren(sessionId);
                return true;
            }));
            assertThat(rootClaimed.await(2, SECONDS)).isTrue();
            var logout = executor.submit(() -> inTransaction(() ->
                webSessions.revokeCurrent(
                    sessionId,
                    fixture.userId(),
                    Instant.now(),
                    "integration logout"
                )
            ));
            Thread.sleep(250);
            releaseLaunch.countDown();
            assertThat(launch.get(5, SECONDS)).isTrue();
            assertThat(logout.get(5, SECONDS)).isTrue();
        }

        assertRootRevoked(sessionId);
        assertNoActiveChildren(sessionId);
    }

    @Test
    void realLaunchExchangeAndRevokeAllShareTheUserRootLockBeforeTheTicket()
        throws Exception {
        String sessionId = token();
        String rawLaunch = token();
        Instant now = Instant.now();
        webSessions.create(activeWebSession(sessionId, token()));

        var ticketLocked = new CountDownLatch(1);
        var releaseExchange = new CountDownLatch(1);
        var launchTickets = new PausingLaunchTicketRepository(
            jdbc,
            ticketLocked,
            releaseExchange
        );
        var tokenCodec = new CollaborationTokenCodec();
        launchTickets.insert(new LaunchTicket.New(
            new TokenDigest(tokenCodec.sha256(rawLaunch)),
            sessionId,
            fixture.userId(),
            1L,
            fixture.projectId(),
            "HOME",
            LaunchTicket.COLLAB_AUDIENCE,
            "/p/" + fixture.projectId() + "/overview",
            null,
            now.plusSeconds(60)
        ));
        CollaborationApplicationService collaboration = mock(CollaborationApplicationService.class);
        when(collaboration.resolveLaunchTarget(fixture.projectId(), "HOME", null))
            .thenReturn(new CollaborationApplicationService.ResolvedLaunchTarget(
                "HOME",
                null,
                "/p/" + fixture.projectId() + "/overview"
            ));
        when(collaboration.enterBoundProjectAtomically(
            any(),
            eq(fixture.projectId()),
            eq("/p/" + fixture.projectId() + "/overview")
        )).thenReturn(new CollaborationDtos.BoundWorkspaceResponse(
            fixture.projectId(),
            "Session Gate Project",
            "PROJECT_MEMBER",
            "项目成员",
            "/p/" + fixture.projectId() + "/overview",
            now.plusSeconds(1800)
        ));
        var exchangeService = new CollaborationLaunchExchangeService(
            launchTickets,
            webSessions,
            lobbySessions,
            collaboration,
            new CsrfNonceService(
                new JdbcCsrfNonceRepository(jdbc),
                tokenCodec,
                Clock.systemUTC(),
                transactionManager
            ),
            tokenCodec,
            Clock.systemUTC()
        );

        var revokeStarted = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var exchange = executor.submit(() -> inTransaction(() ->
                exchangeService.exchange(rawLaunch)
            ));
            assertThat(ticketLocked.await(2, SECONDS)).isTrue();
            var revokeAll = executor.submit(() -> {
                revokeStarted.countDown();
                return inTransaction(() -> revocations.revokeAllForUser(
                    fixture.userId(),
                    fixture.userId(),
                    Instant.now(),
                    "integration revoke all"
                ));
            });
            assertThat(revokeStarted.await(2, SECONDS)).isTrue();
            Thread.sleep(250);
            releaseExchange.countDown();

            assertThat(exchange.get(5, SECONDS).session().projectId())
                .isEqualTo(fixture.projectId());
            assertThat(revokeAll.get(5, SECONDS)).isTrue();
        } finally {
            releaseExchange.countDown();
        }

        assertRootRevoked(sessionId);
        assertThat(activeCount("collab_lobby_sessions", sessionId)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM core_user_web_session_csrf_nonces WHERE session_id = :sessionId AND status = 'ACTIVE'",
            new MapSqlParameterSource("sessionId", sessionId),
            Integer.class
        )).isZero();
    }

    @Test
    void revokeAllCannotMissAChildCreatedByAnInFlightProjectEntry()
        throws Exception {
        String sessionId = token();
        webSessions.create(activeWebSession(sessionId, token()));
        var rootClaimed = new CountDownLatch(1);
        var releaseEntry = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var entry = executor.submit(() -> inTransaction(() -> {
                assertThat(webSessions.claimIfActive(
                    sessionId,
                    fixture.userId(),
                    1L,
                    Instant.now()
                )).isTrue();
                rootClaimed.countDown();
                await(releaseEntry);
                insertBoundChildren(sessionId);
                return true;
            }));
            assertThat(rootClaimed.await(2, SECONDS)).isTrue();
            var revokeAll = executor.submit(() -> inTransaction(() ->
                revocations.revokeAllForUser(
                    fixture.userId(),
                    fixture.userId(),
                    Instant.now(),
                    "integration revoke all"
                )
            ));
            Thread.sleep(250);
            releaseEntry.countDown();
            assertThat(entry.get(5, SECONDS)).isTrue();
            assertThat(revokeAll.get(5, SECONDS)).isTrue();
        }

        assertRootRevoked(sessionId);
        assertNoActiveChildren(sessionId);
    }

    @Test
    void anInjectedFailureRollsBackTheWholeAccountWideRevocation() {
        String sessionId = token();
        webSessions.create(activeWebSession(sessionId, token()));
        insertBoundChildren(sessionId);

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            assertThat(revocations.revokeAllForUser(
                fixture.userId(),
                fixture.userId(),
                Instant.now(),
                "rollback probe"
            )).isTrue();
            throw new IllegalStateException("injected after revocation");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(statusOf("core_user_web_sessions", "session_id", sessionId))
            .isEqualTo("ACTIVE");
        assertThat(statusOf("collab_lobby_sessions", "web_session_id", sessionId))
            .isEqualTo("ACTIVE");
        assertThat(statusOf("collab_workspace_sessions", "web_session_id", sessionId))
            .isEqualTo("ACTIVE");
        assertThat(authVersion()).isEqualTo(1L);
    }

    @Test
    void accountWideRevocationCannotWashOutALegacyMessagingEpisodeDrift() {
        jdbc.update("""
            UPDATE collab_project_members
            SET auth_version = 3,
                messaging_episode = 1,
                messaging_episode_auth_version = 1
            WHERE project_id = :projectId AND id = :memberId
            """, new MapSqlParameterSource()
            .addValue("projectId", fixture.projectId())
            .addValue("memberId", fixture.memberId()));

        assertThat(inTransaction(() -> revocations.revokeAllForUser(
            fixture.userId(),
            fixture.userId(),
            Instant.now(),
            "legacy episode drift probe"
        ))).isTrue();

        assertThat(jdbc.queryForMap("""
            SELECT auth_version, messaging_episode, messaging_episode_auth_version
            FROM collab_project_members
            WHERE project_id = :projectId AND id = :memberId
            """, new MapSqlParameterSource()
            .addValue("projectId", fixture.projectId())
            .addValue("memberId", fixture.memberId())))
            .containsEntry("auth_version", 4L)
            .containsEntry("messaging_episode", 2L)
            .containsEntry("messaging_episode_auth_version", 4L);
    }

    private WebSession activeWebSession(String sessionId, String refreshHash) {
        return new WebSession(
            sessionId,
            fixture.userId(),
            1L,
            refreshHash,
            WebSession.ACTIVE,
            Instant.now().plus(1, ChronoUnit.DAYS)
        );
    }

    private void insertBoundChildren(String sessionId) {
        lobbySessions.insert(new LobbySession.New(
            new TokenDigest(token()),
            fixture.userId(),
            sessionId,
            1L,
            Instant.now().plus(1, ChronoUnit.HOURS)
        ));
        workspaceSessions.upsertBound(new WorkspaceSession.New(
            new TokenDigest(token()),
            sessionId,
            fixture.userId(),
            1L,
            "COLLAB",
            fixture.projectId(),
            fixture.memberId(),
            1L,
            Instant.now().plus(1, ChronoUnit.HOURS)
        ));
    }

    private void assertRootRevoked(String sessionId) {
        var row = jdbc.queryForMap(
            "SELECT status, refresh_token_hash FROM core_user_web_sessions WHERE session_id = :sessionId",
            new MapSqlParameterSource("sessionId", sessionId)
        );
        assertThat(row.get("status")).isEqualTo("REVOKED");
        assertThat(row.get("refresh_token_hash")).isNull();
    }

    private void assertNoActiveChildren(String sessionId) {
        assertThat(activeCount("collab_lobby_sessions", sessionId)).isZero();
        assertThat(activeCount("collab_workspace_sessions", sessionId)).isZero();
    }

    private int activeCount(String table, String sessionId) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM " + table
                + " WHERE web_session_id = :sessionId AND status = 'ACTIVE'",
            new MapSqlParameterSource("sessionId", sessionId),
            Integer.class
        );
        return count == null ? 0 : count;
    }

    private String statusOf(String table, String column, String value) {
        return jdbc.queryForObject(
            "SELECT status FROM " + table + " WHERE " + column + " = :value",
            new MapSqlParameterSource("value", value),
            String.class
        );
    }

    private long authVersion() {
        Long version = jdbc.queryForObject(
            "SELECT auth_version FROM core_users WHERE id = :userId",
            new MapSqlParameterSource("userId", fixture.userId()),
            Long.class
        );
        return version == null ? 0 : version;
    }

    private <T> T inTransaction(Supplier<T> operation) {
        return transaction.execute(status -> operation.get());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, SECONDS)) {
                throw new IllegalStateException("concurrency gate timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("concurrency gate interrupted", exception);
        }
    }

    private static String token() {
        String seed = UUID.randomUUID().toString().replace("-", "");
        return (seed + seed).substring(0, 43);
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record Fixture(
        NamedParameterJdbcTemplate jdbc,
        Long userId,
        Long projectId,
        Long memberId
    ) implements AutoCloseable {

        static Fixture create(NamedParameterJdbcTemplate jdbc) {
            String suffix = UUID.randomUUID().toString().replace("-", "");
            var keyHolder = new GeneratedKeyHolder();
            jdbc.update("""
                INSERT INTO core_users (
                    username, password_hash, display_name, status,
                    auth_version, account_type, deleted
                ) VALUES (
                    :username, '{noop}unused', 'Session Gate Fixture',
                    'ACTIVE', 1, 'COMPANY', 0
                )
                """, new MapSqlParameterSource("username", "session-gate-" + suffix),
                keyHolder, new String[] {"id"});
            Long userId = keyHolder.getKey().longValue();
            Long projectId = jdbc.getJdbcTemplate().queryForObject(
                "SELECT MIN(id) FROM core_projects WHERE status = 'ACTIVE'",
                Long.class
            );
            if (projectId == null) {
                throw new IllegalStateException("isolated candidate has no active project");
            }
            keyHolder = new GeneratedKeyHolder();
            jdbc.update("""
                INSERT INTO collab_project_members (
                    project_id, user_id, member_type, status, auth_version
                ) VALUES (
                    :projectId, :userId, 'INTERNAL', 'ACTIVE', 1
                )
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("userId", userId), keyHolder, new String[] {"id"});
            return new Fixture(jdbc, userId, projectId, keyHolder.getKey().longValue());
        }

        @Override
        public void close() {
            var parameters = new MapSqlParameterSource("userId", userId);
            jdbc.update("DELETE FROM collab_workspace_sessions WHERE user_id = :userId", parameters);
            jdbc.update("DELETE FROM collab_lobby_sessions WHERE user_id = :userId", parameters);
            jdbc.update("DELETE FROM collab_launch_tickets WHERE user_id = :userId", parameters);
            jdbc.update("DELETE FROM mobile_device_sessions WHERE user_id = :userId", parameters);
            jdbc.update("DELETE FROM core_user_web_session_csrf_nonces WHERE session_id IN (SELECT session_id FROM core_user_web_sessions WHERE user_id = :userId)", parameters);
            jdbc.update("DELETE FROM core_user_web_sessions WHERE user_id = :userId", parameters);
            jdbc.update("DELETE FROM collab_project_members WHERE user_id = :userId", parameters);
            jdbc.update("DELETE FROM core_users WHERE id = :userId", parameters);
        }
    }

    private static final class PausingLaunchTicketRepository
        extends JdbcLaunchTicketRepository {

        private final CountDownLatch ticketLocked;
        private final CountDownLatch releaseExchange;

        private PausingLaunchTicketRepository(
            NamedParameterJdbcTemplate jdbc,
            CountDownLatch ticketLocked,
            CountDownLatch releaseExchange
        ) {
            super(jdbc);
            this.ticketLocked = ticketLocked;
            this.releaseExchange = releaseExchange;
        }

        @Override
        public Optional<LaunchTicket> consume(TokenDigest tokenDigest, Instant now) {
            Optional<LaunchTicket> consumed = super.consume(tokenDigest, now);
            ticketLocked.countDown();
            await(releaseExchange);
            return consumed;
        }
    }
}
