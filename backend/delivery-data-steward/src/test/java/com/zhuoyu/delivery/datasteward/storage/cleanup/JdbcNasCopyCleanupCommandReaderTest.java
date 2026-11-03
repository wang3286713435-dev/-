package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcNasCopyCleanupCommandReaderTest {
    private static final String PLAN = "ncp_00000000-0000-0000-0000-000000000001";
    private static final String PAUSED = "{\"planHandle\":\"" + PLAN
        + "\",\"planStatus\":\"PAUSED\",\"rowVersion\":2}";

    @ParameterizedTest
    @MethodSource("damagedReceipts")
    void rejectsNonCanonicalOrDamagedDurableJsonWithoutLeakingIt(String receipt) {
        try (var f = new ReadFixture("COMPLETED", receipt)) {
            assertThatThrownBy(f::read).hasFieldOrPropertyWithValue("code", "NAS_COPY_RECEIPT_INVALID")
                .hasNoCause().hasMessageNotContaining("private-key").hasMessageNotContaining("SELECT");
        }
    }

    static java.util.stream.Stream<String> damagedReceipts() {
        return java.util.stream.Stream.of(
            PAUSED.replace("\"rowVersion\":2", "\"rowVersion\":2,\"rowVersion\":3"),
            PAUSED + " {}", PAUSED.substring(0, PAUSED.length() - 1) + ",\"private-key\":\"secret\"}",
            "{broken SELECT private-key", "\"not-an-object\"", PAUSED.replace(":2}", ":2.5}"),
            PAUSED.replace(":2}", ":-1}"), PAUSED.replace("PAUSED", "UNKNOWN"),
            PAUSED.replace("000000000001", "000000000002"), "{}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"RUNNING", "FAILED"})
    void honestNonCompletedStateHasNoInventedReceipt(String state) {
        try (var f = new ReadFixture(state, null)) {
            assertThat(f.read().status()).isEqualTo(state);
            assertThat(f.read().receipt()).isNull();
        }
    }

    @Test
    void completedWithoutReceiptIsNotInventedFromThePlan() {
        try (var f = new ReadFixture("COMPLETED", null)) {
            assertThatThrownBy(f::read).hasFieldOrPropertyWithValue("code", "NAS_COPY_RECEIPT_INVALID");
        }
    }

    @Test
    void receiptLookupBindsProjectActorPlanCommandAndRequest() {
        try (var f = new ReadFixture("COMPLETED", PAUSED)) {
            assertThatThrownBy(() -> f.transaction.execute(s -> f.reader.read(42, 7, PLAN, 1, "c".repeat(64))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_NOT_FOUND");
            assertThatThrownBy(() -> f.transaction.execute(s -> f.reader.read(41, 8, PLAN, 1, "c".repeat(64))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_NOT_FOUND");
            assertThatThrownBy(() -> f.transaction.execute(s -> f.reader.read(41, 7, PLAN, 1, "d".repeat(64))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_NOT_FOUND");
        }
    }

    @Test
    void replayReturnsThePersistedReceiptNotTheNowChangedPlanOrAnotherReadyBatch() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:cleanup-command-reader-" + UUID.randomUUID()
            + ";MODE=MySQL", "sa", "");
        var jdbc = new JdbcTemplate(source);
        // Keep this isolated in-memory database alive only for this test.
        try (var keepAlive = source.getConnection()) {
            jdbc.execute("""
                CREATE TABLE data_nas_copy_cleanup_plans(
                  plan_handle CHAR(40) PRIMARY KEY, project_id BIGINT, requested_by BIGINT,
                  manifest_digest CHAR(64), status VARCHAR(32), row_version BIGINT,
                  expires_at TIMESTAMP(6), execution_command_id BIGINT,
                  execution_epoch BIGINT DEFAULT 0, execution_token_digest CHAR(64),
                  execution_lease_expires_at TIMESTAMP(6))
                """);
            jdbc.execute("""
                CREATE TABLE data_nas_copy_cleanup_commands(
                  id BIGINT AUTO_INCREMENT PRIMARY KEY, plan_handle CHAR(40), requested_by BIGINT,
                  idempotency_digest CHAR(64), request_digest CHAR(64), operation VARCHAR(16),
                  status VARCHAR(16), safe_receipt_json VARCHAR(4096), created_at TIMESTAMP(6), completed_at TIMESTAMP(6),
                  UNIQUE(plan_handle,requested_by,idempotency_digest))
                """);
            jdbc.execute("""
                CREATE TABLE data_nas_copy_cleanup_items(
                  plan_handle CHAR(40), item_sequence INT, status VARCHAR(24))
                """);
            Instant now = Instant.parse("2026-11-03T04:00:00Z");
            String plan = "ncp_" + UUID.randomUUID();
            String manifest = "a".repeat(64), idempotency = "b".repeat(64), request = "c".repeat(64);
            jdbc.update("""
                INSERT INTO data_nas_copy_cleanup_plans
                  (plan_handle,project_id,requested_by,manifest_digest,status,row_version,expires_at)
                VALUES (?,41,7,?,'DRAFT',1,?)
                """, plan, manifest, Timestamp.from(now.plusSeconds(3600)));
            jdbc.update("INSERT INTO data_nas_copy_cleanup_items VALUES (?,1,'READY')", plan);
            var sql = new NamedParameterJdbcTemplate(source);
            var ledger = new JdbcNasCopyCleanupCommandLedger(sql, Clock.fixed(now, ZoneOffset.UTC));
            var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            var admitted = transaction.execute(status -> ledger.begin(plan, 7, idempotency, request,
                manifest, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
            jdbc.update("UPDATE data_nas_copy_cleanup_items SET status='ABSENT_CONFIRMED'");
            var finished = transaction.execute(status -> ledger.finish(admitted.lease()));
            assertThat(finished.planStatus()).isEqualTo("COMPLETED");
            assertThat(finished.readyItems()).isZero();
            assertThat(finished.absentItems()).isEqualTo(1);

            jdbc.update("UPDATE data_nas_copy_cleanup_plans SET status='DRAFT',row_version=row_version+1");
            jdbc.update("INSERT INTO data_nas_copy_cleanup_items VALUES (?,2,'READY')", plan);
            var replay = transaction.execute(status -> ledger.begin(plan, 7, idempotency, request,
                manifest, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.lease()).isNull();
            assertThat(replay.commandId()).isEqualTo(admitted.commandId());
            var planBeforeRead = jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_plans");
            var commandBeforeRead = jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_commands");
            var itemsBeforeRead = jdbc.queryForList("SELECT * FROM data_nas_copy_cleanup_items ORDER BY item_sequence");

            var stored = transaction.execute(status -> new JdbcNasCopyCleanupCommandReader(sql)
                .read(41, 7, plan, replay.commandId(), request));

            assertThat(stored.commandId()).isEqualTo(admitted.commandId());
            assertThat(stored.operation()).isEqualTo(JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE);
            assertThat(stored.status()).isEqualTo("COMPLETED");
            assertThat(stored.receipt()).isEqualTo(new JdbcNasCopyCleanupCommandReader.SafeReceipt(
                plan, "COMPLETED", finished.rowVersion(), 0L, 0L, 1L, 0L, 0L));
            assertThat(jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_plans")).isEqualTo(planBeforeRead);
            assertThat(jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_commands")).isEqualTo(commandBeforeRead);
            assertThat(jdbc.queryForList("SELECT * FROM data_nas_copy_cleanup_items ORDER BY item_sequence"))
                .isEqualTo(itemsBeforeRead);
        } catch (java.sql.SQLException unavailable) {
            throw new AssertionError("Isolated H2 fixture could not close", unavailable);
        }
    }

    private static final class ReadFixture implements AutoCloseable {
        final java.sql.Connection keepAlive;
        final TransactionTemplate transaction;
        final JdbcNasCopyCleanupCommandReader reader;
        ReadFixture(String state, String receipt) {
            try {
                var source = new DriverManagerDataSource("jdbc:h2:mem:receipt-" + UUID.randomUUID(), "sa", "");
                keepAlive = source.getConnection();
                var jdbc = new JdbcTemplate(source);
                jdbc.execute("CREATE TABLE data_nas_copy_cleanup_plans(plan_handle CHAR(40),project_id BIGINT)");
                // H2's JSON type re-encodes bound Strings; VARCHAR models MySQL JDBC's JSON text result.
                jdbc.execute("""
                    CREATE TABLE data_nas_copy_cleanup_commands(id BIGINT,plan_handle CHAR(40),requested_by BIGINT,
                      request_digest CHAR(64),operation VARCHAR(16),status VARCHAR(16),safe_receipt_json VARCHAR(4096))
                    """);
                jdbc.update("INSERT INTO data_nas_copy_cleanup_plans VALUES (?,41)", PLAN);
                jdbc.update("INSERT INTO data_nas_copy_cleanup_commands VALUES(1,?,7,?,'PAUSE',?,?)",
                    PLAN, "c".repeat(64), state, receipt);
                reader = new JdbcNasCopyCleanupCommandReader(new NamedParameterJdbcTemplate(source));
                transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
                transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            } catch (java.sql.SQLException failure) { throw new AssertionError(failure); }
        }
        JdbcNasCopyCleanupCommandReader.Stored read() {
            return transaction.execute(s -> reader.read(41, 7, PLAN, 1, "c".repeat(64)));
        }
        @Override public void close() {
            try { keepAlive.close(); } catch (java.sql.SQLException failure) { throw new AssertionError(failure); }
        }
    }
}
