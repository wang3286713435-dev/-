package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Command-control DML fixture only, not V114/V115 union or deletion acceptance. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "NAS_COPY_COMMAND_LEASE_MYSQL_URL", matches = ".+")
class NasCopyCleanupCommandLeaseMysqlIntegrationTest {
    private static final String SERVER_UUID = "664d7408-d6da-11f1-8eba-a2b669029979";
    private static final Instant NOW = Instant.parse("2026-11-03T00:00:00Z");
    private static final String MANIFEST = "a".repeat(64);
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private DriverManagerDataSource source;
    private String schema;

    @BeforeAll void createOnlyRandomOwnedSchema() {
        String url = System.getenv("NAS_COPY_COMMAND_LEASE_MYSQL_URL");
        assertThat(url).matches("jdbc:mysql://127\\.0\\.0\\.1:55214/mysql(?:\\?[^#]*)?");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        requireOwnedServer();
        String candidate = "nas_command_lease_test_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + candidate + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        schema = candidate;
        source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        jdbc = new JdbcTemplate(source);
        jdbc.execute("""
            CREATE TABLE data_nas_copy_cleanup_plans (
                plan_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
                manifest_digest CHAR(64),status VARCHAR(32),row_version BIGINT,expires_at TIMESTAMP(6),
                execution_command_id BIGINT NULL,execution_epoch BIGINT NOT NULL DEFAULT 0,
                execution_token_digest CHAR(64),execution_lease_expires_at TIMESTAMP(6))
            """);
        jdbc.execute("""
            CREATE TABLE data_nas_copy_cleanup_commands (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,plan_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin,
                requested_by BIGINT,idempotency_digest CHAR(64),request_digest CHAR(64),operation VARCHAR(16),
                status VARCHAR(16),safe_receipt_json JSON,created_at TIMESTAMP(6),completed_at TIMESTAMP(6),
                UNIQUE KEY uk_request(plan_handle,requested_by,idempotency_digest),
                UNIQUE KEY uk_command_plan(id,plan_handle),
                FOREIGN KEY(plan_handle) REFERENCES data_nas_copy_cleanup_plans(plan_handle))
            """);
        jdbc.execute("""
            ALTER TABLE data_nas_copy_cleanup_plans ADD FOREIGN KEY(execution_command_id,plan_handle)
                REFERENCES data_nas_copy_cleanup_commands(id,plan_handle)
            """);
        jdbc.execute("CREATE TABLE data_nas_copy_cleanup_items(plan_handle CHAR(40),status VARCHAR(24))");
    }

    @AfterAll void dropOnlyRandomOwnedSchemaWithoutStoppingTheContainer() {
        if (schema != null) {
            requireOwnedServer();
            admin.execute("DROP DATABASE `" + schema + "`");
            assertThat(admin.queryForObject("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=?",
                Long.class, schema)).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"OWNED", "CLAIM", "DELETE", "FINISH"})
    void expiryWhileWaitingForThePlanLockRejectsWithoutAnyReceiptOrOwnerMutation(String action) throws Exception {
        var clock = new MutableClock();
        var ledger = new JdbcNasCopyCleanupCommandLedger(new NamedParameterJdbcTemplate(source), clock);
        String plan = plan();
        var admitted = transaction().execute(status -> ledger.begin(plan, 7, "b".repeat(64), "c".repeat(64),
            MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        var planBefore = jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_plans WHERE plan_handle=?", plan);
        var commandBefore = jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_commands WHERE id=?", admitted.commandId());
        var executor = Executors.newSingleThreadExecutor();
        var waiterConnection = new AtomicLong();
        Future<RuntimeException> waiter = null;
        try (Connection locker = source.getConnection()) {
            locker.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            locker.setAutoCommit(false);
            try (var statement = locker.prepareStatement(
                "SELECT plan_handle FROM data_nas_copy_cleanup_plans WHERE plan_handle=? FOR UPDATE")) {
                statement.setString(1, plan);
                try (var rows = statement.executeQuery()) { assertThat(rows.next()).isTrue(); }
            }
            try {
                waiter = executor.submit(() -> {
                    try {
                        transaction().executeWithoutResult(status -> {
                            waiterConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                            switch (action) {
                                case "OWNED" -> ledger.requireOwned(admitted.lease());
                                case "CLAIM" -> ledger.requireClaimable(admitted.lease());
                                case "DELETE" -> ledger.requireDeleteAllowed(admitted.lease());
                                case "FINISH" -> ledger.finish(admitted.lease());
                                default -> throw new AssertionError(action);
                            }
                        });
                        return null;
                    } catch (RuntimeException rejected) { return rejected; }
                });
                awaitActualPlanLockWait(waiterConnection, waiter);
                clock.set(NOW.plusSeconds(301));
                locker.commit();
                assertThat(waiter.get(15, TimeUnit.SECONDS)).isNotNull()
                    .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST").hasNoCause();
                assertThat(jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_plans WHERE plan_handle=?", plan)).isEqualTo(planBefore);
                assertThat(jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_commands WHERE id=?", admitted.commandId())).isEqualTo(commandBefore);
            } finally {
                locker.rollback();
                if (waiter != null) waiter.cancel(true);
            }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void aFreshOwnerStillCompletesUsingTheRealMysqlCasStatements() {
        String plan = plan();
        var ledger = new JdbcNasCopyCleanupCommandLedger(new NamedParameterJdbcTemplate(source), new MutableClock());
        var admitted = transaction().execute(status -> ledger.begin(plan, 7, "b".repeat(64), "c".repeat(64),
            MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        var receipt = transaction().execute(status -> ledger.finish(admitted.lease()));
        assertThat(receipt.planStatus()).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("SELECT status FROM data_nas_copy_cleanup_commands WHERE id=?",
            String.class, admitted.commandId())).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT execution_command_id FROM data_nas_copy_cleanup_plans WHERE plan_handle=?",
            Long.class, plan)).isNull();
    }

    @Test void aSynchronizationOnlyMysqlConnectionIsNotAnActiveManagedTransaction() {
        String plan = plan();
        var planBefore = jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_plans WHERE plan_handle=?", plan);
        var synchronizedSource = new DelegatingDataSource(source) {
            @Override public Connection getConnection() throws java.sql.SQLException {
                var connection = super.getConnection();
                connection.setAutoCommit(false);
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                return connection;
            }
        };
        var ledger = new JdbcNasCopyCleanupCommandLedger(new NamedParameterJdbcTemplate(synchronizedSource), new MutableClock());
        assertThatThrownBy(() -> transaction().executeWithoutResult(status -> {
            var connection = DataSourceUtils.getConnection(synchronizedSource);
            try {
                assertThat(connection.getAutoCommit()).isFalse();
                assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
                assertThat(DataSourceUtils.isConnectionTransactional(connection, synchronizedSource)).isTrue();
                ledger.begin(plan, 7, "b".repeat(64), "c".repeat(64), MANIFEST, 1,
                    JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1);
            } catch (java.sql.SQLException failure) {
                throw new IllegalStateException(failure);
            } finally {
                try { connection.rollback(); }
                catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
                finally { DataSourceUtils.releaseConnection(connection, synchronizedSource); }
            }
        })).hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_TRANSACTION_REQUIRED").hasNoCause();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands WHERE plan_handle=?", Long.class, plan)).isZero();
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_plans WHERE plan_handle=?", plan)).isEqualTo(planBefore);
    }

    private String plan() {
        String handle = "ncp_" + UUID.randomUUID();
        jdbc.update("""
            INSERT INTO data_nas_copy_cleanup_plans(plan_handle,manifest_digest,status,row_version,expires_at)
            VALUES (?,?,'DRAFT',1,?)
            """, handle, MANIFEST, Timestamp.from(NOW.plusSeconds(3600)));
        jdbc.update("INSERT INTO data_nas_copy_cleanup_items VALUES (?,'READY'),(?,'READY')", handle, handle);
        return handle;
    }

    private TransactionTemplate transaction() {
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(20);
        return transaction;
    }

    private void awaitActualPlanLockWait(AtomicLong connectionId, Future<?> waiter) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            assertThat(waiter.isDone()).as("waiter must block on the actual plan row").isFalse();
            if (connectionId.get() > 0 && admin.queryForObject("""
                SELECT COUNT(*) FROM performance_schema.data_lock_waits waiting
                JOIN performance_schema.data_locks requested ON requested.ENGINE=waiting.ENGINE
                    AND requested.ENGINE_LOCK_ID=waiting.REQUESTING_ENGINE_LOCK_ID
                JOIN performance_schema.threads thread ON thread.THREAD_ID=waiting.REQUESTING_THREAD_ID
                WHERE requested.OBJECT_SCHEMA=? AND requested.OBJECT_NAME='data_nas_copy_cleanup_plans'
                    AND thread.PROCESSLIST_ID=?
                """, Long.class, schema, connectionId.get()) > 0) return;
            Thread.sleep(10);
        }
        throw new AssertionError("Expected a schema-scoped real MySQL row-lock wait");
    }

    private void requireOwnedServer() {
        assertThat(admin.queryForObject("SELECT @@server_uuid", String.class)).isEqualTo(SERVER_UUID);
        assertThat(admin.queryForObject("SELECT VERSION()", String.class)).matches("8\\.4\\.[0-9]+.*");
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> value;
        private final ZoneId zone;
        MutableClock() { this(new AtomicReference<>(NOW), ZoneOffset.UTC); }
        private MutableClock(AtomicReference<Instant> value, ZoneId zone) { this.value = value; this.zone = zone; }
        void set(Instant instant) { value.set(instant); }
        @Override public Instant instant() { return value.get(); }
        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId zone) { return new MutableClock(value, zone); }
    }
}
