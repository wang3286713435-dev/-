package com.zhuoyu.delivery.collaboration.security.csrf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class CsrfNonceServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-28T06:00:00Z");
    private static final String SESSION_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String SESSION_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String SESSION_C = "ccccccccccccccccccccccccccccccccccccccccccc";
    private static final long USER_ID = 7L;
    private static final long AUTH_VERSION = 4L;

    private NamedParameterJdbcTemplate jdbc;
    private JdbcCsrfNonceRepository repository;
    private CollaborationTokenCodec tokenCodec;
    private PlatformTransactionManager transactionManager;
    private CsrfNonceService service;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:csrf-nonce-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbc = new NamedParameterJdbcTemplate(dataSource);
        transactionManager = new DataSourceTransactionManager(dataSource);
        createTables();
        repository = new JdbcCsrfNonceRepository(jdbc);
        tokenCodec = new CollaborationTokenCodec();
        service = serviceAt(NOW);
        insertRootSession(SESSION_A, USER_ID, AUTH_VERSION, "ACTIVE", NOW.plusSeconds(3600));
    }

    @Test
    void nonceTransactionsUseReadCommittedIsolation() throws Exception {
        var field = CsrfNonceService.class.getDeclaredField("transactionTemplate");
        field.setAccessible(true);
        var template = (TransactionTemplate) field.get(service);

        assertThat(template.getIsolationLevel())
            .isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Test
    void issueLocksValidRootAndPersistsOnlyNonceDigest() {
        IssuedCsrfNonce issued = service.issue(SESSION_A, USER_ID, AUTH_VERSION);

        assertThat(issued.nonce()).hasSize(43);
        assertThat(issued.expiresAt()).isEqualTo(NOW.plusSeconds(600));
        Map<String, Object> row = jdbc.queryForMap("""
            SELECT session_id, nonce_hash, status, expires_at, last_used_at, revoked_at
            FROM core_user_web_session_csrf_nonces
            """, Map.of());
        assertThat(row)
            .containsEntry("SESSION_ID", SESSION_A)
            .containsEntry("NONCE_HASH", tokenCodec.sha256(issued.nonce()))
            .containsEntry("STATUS", "ACTIVE")
            .containsEntry("LAST_USED_AT", null)
            .containsEntry("REVOKED_AT", null);
        assertThat(((Timestamp) row.get("EXPIRES_AT")).toInstant()).isEqualTo(issued.expiresAt());
        assertThat(row.values()).doesNotContain(issued.nonce());
    }

    @Test
    void issueCapsNonceExpiryAtRootSessionExpiry() {
        jdbc.update("""
            UPDATE core_user_web_sessions
            SET expires_at = :expiresAt
            WHERE session_id = :sessionId
            """, new MapSqlParameterSource()
            .addValue("sessionId", SESSION_A)
            .addValue("expiresAt", Timestamp.from(NOW.plusSeconds(90))));

        IssuedCsrfNonce issued = service.issue(SESSION_A, USER_ID, AUTH_VERSION);

        assertThat(issued.expiresAt()).isEqualTo(NOW.plusSeconds(90));
    }

    @Test
    void issueRejectsWrongBindingRevokedRootAndExpiredRootWithoutWritingNonce() {
        assertRootInvalid(() -> service.issue(SESSION_A, 99L, AUTH_VERSION));
        assertRootInvalid(() -> service.issue(SESSION_A, USER_ID, AUTH_VERSION + 1));

        jdbc.update("""
            UPDATE core_user_web_sessions
            SET status = 'REVOKED'
            WHERE session_id = :sessionId
            """, Map.of("sessionId", SESSION_A));
        assertRootInvalid(() -> service.issue(SESSION_A, USER_ID, AUTH_VERSION));

        insertRootSession(SESSION_B, USER_ID, AUTH_VERSION, "ACTIVE", NOW);
        assertRootInvalid(() -> service.issue(SESSION_B, USER_ID, AUTH_VERSION));
        assertThat(activeNonceCount(SESSION_A) + activeNonceCount(SESSION_B)).isZero();
    }

    @Test
    void ninthNonceRevokesOnlyOldestNeverUsedNonceAndKeepsRecentlyUsedNonce() {
        List<IssuedCsrfNonce> issued = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            issued.add(service.issue(SESSION_A, USER_ID, AUTH_VERSION));
        }
        service.validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION, issued.getFirst().nonce());

        IssuedCsrfNonce ninth = service.issue(SESSION_A, USER_ID, AUTH_VERSION);

        assertThat(ninth.nonce()).isNotIn(issued.stream().map(IssuedCsrfNonce::nonce).toList());
        assertThat(activeNonceCount(SESSION_A)).isEqualTo(8);
        assertThat(revokedNonceCount(SESSION_A)).isEqualTo(1);
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT nonce_hash, status, last_used_at, revoked_at
            FROM core_user_web_session_csrf_nonces
            WHERE session_id = :sessionId
            ORDER BY id
            """, Map.of("sessionId", SESSION_A));
        assertThat(rows).hasSize(9);
        assertThat(rows.get(0))
            .containsEntry("NONCE_HASH", tokenCodec.sha256(issued.getFirst().nonce()))
            .containsEntry("STATUS", "ACTIVE");
        assertThat(rows.get(0).get("LAST_USED_AT")).isNotNull();
        assertThat(rows.get(1))
            .containsEntry("NONCE_HASH", tokenCodec.sha256(issued.get(1).nonce()))
            .containsEntry("STATUS", "REVOKED");
        assertThat(((Timestamp) rows.get(1).get("REVOKED_AT")).toInstant()).isEqualTo(NOW);
        assertThat(rows.subList(2, 9))
            .allSatisfy(row -> assertThat(row).containsEntry("STATUS", "ACTIVE"));
    }

    @Test
    void concurrentIssuanceSerializesOnRootAndNeverLeavesMoreThanEightActive() throws Exception {
        for (int index = 0; index < 7; index++) {
            service.issue(SESSION_A, USER_ID, AUTH_VERSION);
        }
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            Future<IssuedCsrfNonce> first = executor.submit(() -> issueAfterBarrier(ready, start));
            Future<IssuedCsrfNonce> second = executor.submit(() -> issueAfterBarrier(ready, start));
            ready.await();
            start.countDown();

            assertThat(first.get().nonce()).isNotEqualTo(second.get().nonce());
            assertThat(activeNonceCount(SESSION_A)).isEqualTo(8);
            assertThat(revokedNonceCount(SESSION_A)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void failedNinthInsertRollsBackItsEvictionInTheServiceTransaction() {
        List<IssuedCsrfNonce> issued = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            issued.add(service.issue(SESSION_A, USER_ID, AUTH_VERSION));
        }
        String duplicateRawNonce = issued.getFirst().nonce();
        CollaborationTokenCodec collidingCodec = mock(CollaborationTokenCodec.class);
        when(collidingCodec.randomToken()).thenReturn(duplicateRawNonce);
        when(collidingCodec.sha256(duplicateRawNonce)).thenReturn(tokenCodec.sha256(duplicateRawNonce));
        var collidingService = new CsrfNonceService(
            repository,
            collidingCodec,
            Clock.fixed(NOW, ZoneOffset.UTC),
            transactionManager
        );

        assertThatThrownBy(() -> collidingService.issue(SESSION_A, USER_ID, AUTH_VERSION))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(activeNonceCount(SESSION_A)).isEqualTo(8);
        assertThat(revokedNonceCount(SESSION_A)).isZero();
    }

    @Test
    void alternatingTabNoncesRemainIndependentlyValidAndAreBoundToSidAndAuthVersion() {
        insertRootSession(SESSION_B, USER_ID, AUTH_VERSION, "ACTIVE", NOW.plusSeconds(3600));
        IssuedCsrfNonce tabA = service.issue(SESSION_A, USER_ID, AUTH_VERSION);
        IssuedCsrfNonce tabB = service.issue(SESSION_A, USER_ID, AUTH_VERSION);

        serviceAt(NOW.plusSeconds(1)).validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION, tabA.nonce());
        serviceAt(NOW.plusSeconds(2)).validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION, tabB.nonce());
        serviceAt(NOW.plusSeconds(3)).validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION, tabA.nonce());
        serviceAt(NOW.plusSeconds(4)).validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION, tabB.nonce());

        assertThat(lastUsedAt(tabA)).isEqualTo(NOW.plusSeconds(3));
        assertThat(lastUsedAt(tabB)).isEqualTo(NOW.plusSeconds(4));
        assertThat(activeNonceCount(SESSION_A)).isEqualTo(2);
        assertCsrfInvalid(() -> service.validateAndTouch(SESSION_A, USER_ID + 1, AUTH_VERSION, tabA.nonce()));
        assertCsrfInvalid(() -> service.validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION + 1, tabA.nonce()));
        assertCsrfInvalid(() -> service.validateAndTouch(SESSION_B, USER_ID, AUTH_VERSION, tabA.nonce()));
        assertThat(activeNonceCount(SESSION_A)).isEqualTo(2);
    }

    @Test
    void validateRejectsExpiredOrRevokedNonceAndRevokedRootWithoutTouchingThem() {
        IssuedCsrfNonce expired = service.issue(SESSION_A, USER_ID, AUTH_VERSION);
        assertCsrfInvalid(() -> serviceAt(NOW.plusSeconds(601))
            .validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION, expired.nonce()));
        assertThat(lastUsedAt(expired)).isNull();

        insertRootSession(SESSION_B, USER_ID, AUTH_VERSION, "ACTIVE", NOW.plusSeconds(3600));
        IssuedCsrfNonce revokedNonce = service.issue(SESSION_B, USER_ID, AUTH_VERSION);
        jdbc.update("""
            UPDATE core_user_web_session_csrf_nonces
            SET status = 'REVOKED', revoked_at = :now
            WHERE nonce_hash = :nonceHash
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(NOW))
            .addValue("nonceHash", tokenCodec.sha256(revokedNonce.nonce())));
        assertCsrfInvalid(() -> service.validateAndTouch(SESSION_B, USER_ID, AUTH_VERSION, revokedNonce.nonce()));
        assertThat(lastUsedAt(revokedNonce)).isNull();

        insertRootSession(SESSION_C, USER_ID, AUTH_VERSION, "ACTIVE", NOW.plusSeconds(3600));
        IssuedCsrfNonce invalidRoot = service.issue(SESSION_C, USER_ID, AUTH_VERSION);
        jdbc.update("""
            UPDATE core_user_web_sessions
            SET status = 'REVOKED'
            WHERE session_id = :sessionId
            """, Map.of("sessionId", SESSION_C));
        assertCsrfInvalid(() -> service.validateAndTouch(SESSION_C, USER_ID, AUTH_VERSION, invalidRoot.nonce()));
        assertThat(lastUsedAt(invalidRoot)).isNull();
    }

    @Test
    void revokeBySessionIdRevokesOnlyThatSessionsNonces() {
        insertRootSession(SESSION_B, USER_ID, AUTH_VERSION, "ACTIVE", NOW.plusSeconds(3600));
        IssuedCsrfNonce firstA = service.issue(SESSION_A, USER_ID, AUTH_VERSION);
        IssuedCsrfNonce secondA = service.issue(SESSION_A, USER_ID, AUTH_VERSION);
        IssuedCsrfNonce nonceB = service.issue(SESSION_B, USER_ID, AUTH_VERSION);

        assertThat(service.revokeBySessionId(SESSION_A)).isEqualTo(2);

        assertThat(activeNonceCount(SESSION_A)).isZero();
        assertThat(revokedNonceCount(SESSION_A)).isEqualTo(2);
        assertCsrfInvalid(() -> service.validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION, firstA.nonce()));
        assertCsrfInvalid(() -> service.validateAndTouch(SESSION_A, USER_ID, AUTH_VERSION, secondA.nonce()));
        service.validateAndTouch(SESSION_B, USER_ID, AUTH_VERSION, nonceB.nonce());
        assertThat(activeNonceCount(SESSION_B)).isEqualTo(1);
    }

    private IssuedCsrfNonce issueAfterBarrier(CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        start.await();
        return service.issue(SESSION_A, USER_ID, AUTH_VERSION);
    }

    private CsrfNonceService serviceAt(Instant instant) {
        return new CsrfNonceService(
            repository,
            tokenCodec,
            Clock.fixed(instant, ZoneOffset.UTC),
            transactionManager
        );
    }

    private void insertRootSession(
        String sessionId,
        long userId,
        long authVersion,
        String status,
        Instant expiresAt
    ) {
        jdbc.update("""
            INSERT INTO core_user_web_sessions (
                session_id, user_id, account_auth_version, status, expires_at
            ) VALUES (
                :sessionId, :userId, :accountAuthVersion, :status, :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("userId", userId)
            .addValue("accountAuthVersion", authVersion)
            .addValue("status", status)
            .addValue("expiresAt", Timestamp.from(expiresAt)));
    }

    private int activeNonceCount(String sessionId) {
        return jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_web_session_csrf_nonces
            WHERE session_id = :sessionId
              AND status = 'ACTIVE'
            """, Map.of("sessionId", sessionId), Integer.class);
    }

    private int revokedNonceCount(String sessionId) {
        return jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_web_session_csrf_nonces
            WHERE session_id = :sessionId
              AND status = 'REVOKED'
            """, Map.of("sessionId", sessionId), Integer.class);
    }

    private Instant lastUsedAt(IssuedCsrfNonce nonce) {
        Timestamp value = jdbc.queryForObject("""
            SELECT last_used_at
            FROM core_user_web_session_csrf_nonces
            WHERE nonce_hash = :nonceHash
            """, Map.of("nonceHash", tokenCodec.sha256(nonce.nonce())), Timestamp.class);
        return value == null ? null : value.toInstant();
    }

    private void assertRootInvalid(ThrowingCallable action) {
        assertThatThrownBy(action)
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_WEB_SESSION_INVALID");
    }

    private void assertCsrfInvalid(ThrowingCallable action) {
        assertThatThrownBy(action)
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_CSRF_INVALID");
    }

    private void createTables() {
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_user_web_sessions (
                session_id CHAR(43) PRIMARY KEY,
                user_id BIGINT NOT NULL,
                account_auth_version BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL,
                expires_at TIMESTAMP NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_user_web_session_csrf_nonces (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                session_id CHAR(43) NOT NULL,
                nonce_hash CHAR(43) NOT NULL UNIQUE,
                status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                expires_at TIMESTAMP NOT NULL,
                last_used_at TIMESTAMP NULL,
                revoked_at TIMESTAMP NULL,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                FOREIGN KEY (session_id) REFERENCES core_user_web_sessions(session_id)
            )
            """);
    }
}
