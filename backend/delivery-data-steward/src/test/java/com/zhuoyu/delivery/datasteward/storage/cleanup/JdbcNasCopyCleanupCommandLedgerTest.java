package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcNasCopyCleanupCommandLedgerTest {
    private static final Instant NOW = Instant.parse("2026-11-02T12:00:00Z");
    private static final String MANIFEST = "a".repeat(64);
    private static final String IDEMPOTENCY = "b".repeat(64);
    private static final String REQUEST = "c".repeat(64);

    @Test
    void replayDoesNotAdmitAnotherBatchOrAdvanceThePlan() {
        var fixture = fixture();
        var first = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3));
        var replay = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3));

        assertThat(first.replayed()).isFalse();
        assertThat(first.lease()).isNotNull();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.commandId()).isEqualTo(first.commandId());
        assertThat(replay.lease()).isNull();
        assertThat(fixture.jdbc().queryForObject("SELECT row_version FROM data_nas_copy_cleanup_plans", Long.class))
            .isEqualTo(2);
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class))
            .isEqualTo(1);
    }

    @Test
    void aDifferentCommandCannotDisplaceAnUnexpiredOwner() {
        var fixture = fixture();
        fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3));
        assertThatThrownBy(() -> fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            "d".repeat(64), REQUEST, MANIFEST, 2, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_BUSY").hasNoCause();
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class))
            .isEqualTo(1);
    }

    @Test
    void aStalePlanVersionDoesNotCreateACommand() {
        var fixture = fixture();
        assertThatThrownBy(() -> fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 0, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_CHANGED").hasNoCause();
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class))
            .isZero();
    }

    @Test
    void aDifferentManifestCannotReuseOrStartACommand() {
        var fixture = fixture();
        assertThatThrownBy(() -> fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, "e".repeat(64), 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_MANIFEST_CHANGED").hasNoCause();
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class))
            .isZero();
    }

    @Test
    void anExpiredPlanCannotStartANewDeleteBatch() {
        var fixture = fixture();
        fixture.jdbc().update("UPDATE data_nas_copy_cleanup_plans SET expires_at=?", java.sql.Timestamp.from(NOW));
        assertThatThrownBy(() -> fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_EXPIRED").hasNoCause();
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class))
            .isZero();
    }

    @Test
    void aBatchCannotExpandBeyondTenItems() {
        var fixture = fixture();
        assertThatThrownBy(() -> fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 11)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_INVALID").hasNoCause();
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class))
            .isZero();
    }

    @Test
    void anExpiredExecutionLeaseCannotAuthorizeMoreWork() {
        var fixture = fixture();
        var admitted = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3));
        var later = new JdbcNasCopyCleanupCommandLedger(new NamedParameterJdbcTemplate(fixture.jdbc()),
            Clock.fixed(NOW.plusSeconds(300), ZoneOffset.UTC));
        assertThatThrownBy(() -> fixture.transactions().executeWithoutResult(status -> later.requireOwned(admitted.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST").hasNoCause();
    }

    @Test
    void explicitRecoveryFencesAnExpiredCommandWithoutReplayingItsBatch() {
        var fixture = fixture();
        var first = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3));
        var later = new JdbcNasCopyCleanupCommandLedger(new NamedParameterJdbcTemplate(fixture.jdbc()),
            Clock.fixed(NOW.plusSeconds(301), ZoneOffset.UTC));
        var recovered = fixture.transactions().execute(status -> later.begin(fixture.plan(), 7,
            "d".repeat(64), "e".repeat(64), MANIFEST, 2, JdbcNasCopyCleanupCommandLedger.Operation.RETRY, 1));
        assertThat(recovered.replayed()).isFalse();
        assertThat(recovered.commandId()).isNotEqualTo(first.commandId());
        fixture.transactions().executeWithoutResult(status -> later.requireOwned(recovered.lease()));
        assertThatThrownBy(() -> fixture.transactions().executeWithoutResult(status -> fixture.ledger().requireOwned(first.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST");
        assertThat(fixture.jdbc().queryForObject("SELECT status FROM data_nas_copy_cleanup_commands WHERE id=?",
            String.class, first.commandId())).isEqualTo("FAILED");
    }

    @Test
    void pauseStopsNewClaimsWithoutErasingTheOwnedOperation() {
        var fixture = fixture();
        var first = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3));
        var paused = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            "d".repeat(64), "e".repeat(64), MANIFEST, 2, JdbcNasCopyCleanupCommandLedger.Operation.PAUSE, 0));
        assertThat(paused.lease()).isNull();
        assertThat(fixture.jdbc().queryForObject("SELECT status FROM data_nas_copy_cleanup_plans", String.class))
            .isEqualTo("PAUSING");
        fixture.transactions().executeWithoutResult(status -> fixture.ledger().requireOwned(first.lease()));
        assertThatThrownBy(() -> fixture.transactions().executeWithoutResult(status -> fixture.ledger().requireClaimable(first.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_PAUSED");
        assertThat(fixture.jdbc().queryForObject("SELECT execution_command_id FROM data_nas_copy_cleanup_plans", Long.class))
            .isEqualTo(first.commandId());
    }

    @Test
    void aCompletedPlanCannotBeReopenedAsANewExecution() {
        var fixture = fixture();
        fixture.jdbc().update("UPDATE data_nas_copy_cleanup_plans SET status='COMPLETED'");
        assertThatThrownBy(() -> fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 3)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_STATE_INVALID");
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class)).isZero();
    }

    @Test
    void expiredPlanRecoveryMayInspectButCannotIssueAnotherDelete() {
        var fixture = fixture();
        fixture.jdbc().update("UPDATE data_nas_copy_cleanup_plans SET expires_at=?", java.sql.Timestamp.from(NOW));
        var admitted = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.RETRY, 1));
        fixture.transactions().executeWithoutResult(status -> fixture.ledger().requireOwned(admitted.lease()));
        assertThatThrownBy(() -> fixture.transactions().executeWithoutResult(status -> fixture.ledger().requireDeleteAllowed(admitted.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_EXPIRED");
    }

    @Test
    void finishingABoundedBatchKeepsUnprocessedItemsAndPersistsOneReceipt() {
        var fixture = fixture();
        var admitted = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        fixture.jdbc().update("UPDATE data_nas_copy_cleanup_items SET status='ABSENT_CONFIRMED' WHERE item_sequence=1");
        var receipt = fixture.transactions().execute(status -> fixture.ledger().finish(admitted.lease()));
        assertThat(receipt.planStatus()).isEqualTo("DRAFT");
        assertThat(receipt.readyItems()).isEqualTo(1);
        assertThat(receipt.absentItems()).isEqualTo(1);
        assertThat(fixture.jdbc().queryForObject("SELECT execution_command_id FROM data_nas_copy_cleanup_plans", Long.class))
            .isNull();
        assertThat(fixture.jdbc().queryForObject("SELECT status FROM data_nas_copy_cleanup_commands", String.class))
            .isEqualTo("COMPLETED");
        assertThat(fixture.jdbc().queryForObject("SELECT safe_receipt_json FROM data_nas_copy_cleanup_commands", String.class))
            .contains("DRAFT", "readyItems", "absentItems").doesNotContain("token", "bucket", "objectKey");
        assertThatThrownBy(() -> fixture.transactions().executeWithoutResult(status -> fixture.ledger().requireOwned(admitted.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST");
    }

    @Test
    void completionAndItsReceiptRollBackWithTheCallingAuditTransaction() {
        var fixture = fixture();
        var admitted = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        assertThatThrownBy(() -> fixture.transactions().executeWithoutResult(status -> {
            fixture.ledger().finish(admitted.lease());
            throw new IllegalStateException("synthetic audit failure");
        })).hasMessage("synthetic audit failure");
        assertThat(fixture.jdbc().queryForObject("SELECT status FROM data_nas_copy_cleanup_commands", String.class))
            .isEqualTo("RUNNING");
        assertThat(fixture.jdbc().queryForObject("SELECT safe_receipt_json FROM data_nas_copy_cleanup_commands", String.class))
            .isNull();
        fixture.transactions().executeWithoutResult(status -> fixture.ledger().requireOwned(admitted.lease()));
    }

    @Test
    void reusingAnIdempotencyKeyForADifferentRequestFailsClosed() {
        var fixture = fixture();
        fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        assertThatThrownBy(() -> fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, "f".repeat(64), MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class)).isEqualTo(1);
    }

    @Test
    void onlyReadCommittedTransactionsMayAdmitCommands() {
        var fixture = fixture();
        assertThatThrownBy(() -> fixture.ledger().begin(fixture.plan(), 7, IDEMPOTENCY, REQUEST, MANIFEST, 1,
            JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_TRANSACTION_REQUIRED");
        fixture.transactions().setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThatThrownBy(() -> fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_TRANSACTION_REQUIRED");
    }

    @Test
    void anotherDataSourcesTransactionCannotAdmitOrPersistACommand() {
        var transactionOwner = fixture();
        var autonomousLedger = fixture();
        assertThatThrownBy(() -> transactionOwner.transactions().executeWithoutResult(status ->
            autonomousLedger.ledger().begin(autonomousLedger.plan(), 7, IDEMPOTENCY, REQUEST, MANIFEST, 1,
                JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_TRANSACTION_REQUIRED").hasNoCause();
        assertThat(autonomousLedger.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class)).isZero();
        assertThat(autonomousLedger.jdbc().queryForObject("SELECT row_version FROM data_nas_copy_cleanup_plans", Long.class)).isEqualTo(1);
        assertThat(autonomousLedger.jdbc().queryForObject("SELECT execution_command_id FROM data_nas_copy_cleanup_plans", Long.class)).isNull();
    }

    @Test
    void aSynchronizedConnectionWithoutThisDataSourcesActiveTransactionCannotAdmit() {
        var transactionOwner = fixture();
        var target = fixture();
        var synchronizedSource = new DelegatingDataSource(target.jdbc().getDataSource()) {
            @Override public java.sql.Connection getConnection() throws java.sql.SQLException {
                var connection = super.getConnection();
                connection.setAutoCommit(false);
                connection.setTransactionIsolation(java.sql.Connection.TRANSACTION_READ_COMMITTED);
                return connection;
            }
        };
        var ledger = new JdbcNasCopyCleanupCommandLedger(new NamedParameterJdbcTemplate(synchronizedSource),
            Clock.fixed(NOW, ZoneOffset.UTC));
        assertThatThrownBy(() -> transactionOwner.transactions().executeWithoutResult(status -> {
            var connection = DataSourceUtils.getConnection(synchronizedSource);
            try {
                assertThat(connection.getAutoCommit()).isFalse();
                assertThat(connection.getTransactionIsolation()).isEqualTo(java.sql.Connection.TRANSACTION_READ_COMMITTED);
                assertThat(DataSourceUtils.isConnectionTransactional(connection, synchronizedSource)).isTrue();
                ledger.begin(target.plan(), 7, IDEMPOTENCY, REQUEST, MANIFEST, 1,
                    JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1);
            } catch (java.sql.SQLException failure) {
                throw new IllegalStateException(failure);
            } finally {
                try { connection.rollback(); }
                catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
                finally { DataSourceUtils.releaseConnection(connection, synchronizedSource); }
            }
        })).hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_TRANSACTION_REQUIRED").hasNoCause();
        assertThat(target.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class)).isZero();
        assertThat(target.jdbc().queryForObject("SELECT row_version FROM data_nas_copy_cleanup_plans", Long.class)).isEqualTo(1);
        assertThat(target.jdbc().queryForObject("SELECT execution_command_id FROM data_nas_copy_cleanup_plans", Long.class)).isNull();
    }

    @Test
    void emptyParticipationProbeDoesNotPoisonACallersCaughtBusinessRejection() {
        var fixture = fixture();
        fixture.transactions().executeWithoutResult(status -> {
            assertThatThrownBy(() -> fixture.ledger().begin(fixture.plan(), 7, IDEMPOTENCY, REQUEST,
                "f".repeat(64), 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_MANIFEST_CHANGED");
            assertThat(status.isRollbackOnly()).isFalse();
        });
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class)).isZero();
        assertThat(fixture.jdbc().queryForObject("SELECT row_version FROM data_nas_copy_cleanup_plans", Long.class)).isEqualTo(1);
    }

    @Test
    void finishRejectsExpiryAfterSummaryReadBeforeAnyReceiptOrOwnerWrite() {
        var fixture = fixture();
        var clock = new MutableClock();
        var sql = spy(new NamedParameterJdbcTemplate(fixture.jdbc()));
        var ledger = new JdbcNasCopyCleanupCommandLedger(sql, clock);
        var admitted = fixture.transactions().execute(status -> ledger.begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        var planBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans");
        var commandBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands");
        doAnswer(invocation -> {
            Object rows = invocation.callRealMethod();
            clock.set(NOW.plusSeconds(301));
            return rows;
        }).when(sql).queryForList(contains("COUNT(*) AS item_count"), any(SqlParameterSource.class));
        assertThatThrownBy(() -> fixture.transactions().execute(status -> ledger.finish(admitted.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST").hasNoCause();
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans")).isEqualTo(planBefore);
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands")).isEqualTo(commandBefore);
    }

    @Test
    void finishRejectsExpiryBetweenReceiptAndOwnerCasAndRollsBackBoth() {
        var fixture = fixture();
        var clock = new MutableClock();
        var sql = spy(new NamedParameterJdbcTemplate(fixture.jdbc()));
        var ledger = new JdbcNasCopyCleanupCommandLedger(sql, clock);
        var admitted = fixture.transactions().execute(status -> ledger.begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        var planBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans");
        var commandBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands");
        doAnswer(invocation -> {
            Object changed = invocation.callRealMethod();
            clock.set(NOW.plusSeconds(300));
            return changed;
        }).when(sql).update(contains("SET status='COMPLETED'"), any(SqlParameterSource.class));
        assertThatThrownBy(() -> fixture.transactions().execute(status -> ledger.finish(admitted.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST").hasNoCause();
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans")).isEqualTo(planBefore);
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands")).isEqualTo(commandBefore);
    }

    @Test
    void finishRejectsExpiryDuringTheFinalOwnerCasAndRollsBackItsReceipt() {
        var fixture = fixture();
        var clock = new MutableClock();
        var sql = spy(new NamedParameterJdbcTemplate(fixture.jdbc()));
        var ledger = new JdbcNasCopyCleanupCommandLedger(sql, clock);
        var admitted = fixture.transactions().execute(status -> ledger.begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        var planBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans");
        var commandBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands");
        doAnswer(invocation -> {
            Object changed = invocation.callRealMethod();
            clock.set(NOW.plusSeconds(300));
            return changed;
        }).when(sql).update(contains("UPDATE data_nas_copy_cleanup_plans SET status=:next"), any(SqlParameterSource.class));
        assertThatThrownBy(() -> fixture.transactions().execute(status -> ledger.finish(admitted.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST").hasNoCause();
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans")).isEqualTo(planBefore);
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands")).isEqualTo(commandBefore);
    }

    @Test
    void catchingExpiryAfterAReceiptWriteCannotCommitPartialCompletion() {
        var fixture = fixture();
        var clock = new MutableClock();
        var sql = spy(new NamedParameterJdbcTemplate(fixture.jdbc()));
        var ledger = new JdbcNasCopyCleanupCommandLedger(sql, clock);
        var admitted = fixture.transactions().execute(status -> ledger.begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        var planBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans");
        var commandBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands");
        doAnswer(invocation -> {
            Object changed = invocation.callRealMethod();
            clock.set(NOW.plusSeconds(300));
            return changed;
        }).when(sql).update(contains("SET status='COMPLETED'"), any(SqlParameterSource.class));
        assertThatThrownBy(() -> fixture.transactions().executeWithoutResult(status -> {
            assertThatThrownBy(() -> ledger.finish(admitted.lease()))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST");
            assertThat(status.isRollbackOnly()).isTrue();
        })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans")).isEqualTo(planBefore);
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands")).isEqualTo(commandBefore);
    }

    @Test
    void finalOwnerCasBindsTheExactLeaseAndANewTimeAfterTheReceiptWrite() {
        var fixture = fixture();
        var clock = new MutableClock();
        var sql = spy(new NamedParameterJdbcTemplate(fixture.jdbc()));
        var ledger = new JdbcNasCopyCleanupCommandLedger(sql, clock);
        var admitted = fixture.transactions().execute(status -> ledger.begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        doAnswer(invocation -> {
            Object changed = invocation.callRealMethod();
            clock.set(NOW.plusSeconds(299));
            return changed;
        }).when(sql).update(contains("SET status='COMPLETED'"), any(SqlParameterSource.class));
        doAnswer(invocation -> {
            String statement = invocation.getArgument(0);
            SqlParameterSource parameters = invocation.getArgument(1);
            assertThat(statement).contains("execution_command_id=:command", "execution_epoch=:epoch",
                "execution_token_digest=:token", "execution_lease_expires_at=:expires", "execution_lease_expires_at>:now");
            assertThat(parameters.getValue("now")).isEqualTo(java.sql.Timestamp.from(NOW.plusSeconds(299)));
            assertThat(parameters.getValue("expires")).isEqualTo(java.sql.Timestamp.from(NOW.plusSeconds(300)));
            return invocation.callRealMethod();
        }).when(sql).update(contains("UPDATE data_nas_copy_cleanup_plans SET status=:next"), any(SqlParameterSource.class));
        var receipt = fixture.transactions().execute(status -> ledger.finish(admitted.lease()));
        assertThat(receipt.planStatus()).isEqualTo("DRAFT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLAIM", "DELETE"})
    void admissionRejectsExpiryDuringItsLastReadWithoutChangingAuthority(String action) {
        var fixture = fixture();
        var clock = new MutableClock();
        var sql = spy(new NamedParameterJdbcTemplate(fixture.jdbc()));
        var ledger = new JdbcNasCopyCleanupCommandLedger(sql, clock);
        var admitted = fixture.transactions().execute(status -> ledger.begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        var planBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans");
        var commandBefore = fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands");
        if ("CLAIM".equals(action)) {
            doAnswer(invocation -> {
                Object row = invocation.callRealMethod();
                clock.set(NOW.plusSeconds(300));
                return row;
            }).when(sql).queryForMap(contains("SELECT status,expires_at FROM"), any(SqlParameterSource.class));
        } else {
            doAnswer(invocation -> {
                Object expiry = invocation.callRealMethod();
                clock.set(NOW.plusSeconds(300));
                return expiry;
            }).when(sql).queryForObject(contains("SELECT expires_at FROM"), any(SqlParameterSource.class), eq(java.sql.Timestamp.class));
        }
        assertThatThrownBy(() -> fixture.transactions().executeWithoutResult(status -> {
            if ("CLAIM".equals(action)) ledger.requireClaimable(admitted.lease());
            else ledger.requireDeleteAllowed(admitted.lease());
        })).hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST").hasNoCause();
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_plans")).isEqualTo(planBefore);
        assertThat(fixture.jdbc().queryForMap("SELECT * FROM data_nas_copy_cleanup_commands")).isEqualTo(commandBefore);
    }

    @Test
    void pauseReceiptIsIdempotentAndOwnedCompletionRemainsPaused() throws Exception {
        var fixture = fixture();
        var admitted = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        var paused = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            "d".repeat(64), "e".repeat(64), MANIFEST, 2, JdbcNasCopyCleanupCommandLedger.Operation.PAUSE, 0));
        var replay = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            "d".repeat(64), "e".repeat(64), MANIFEST, 2, JdbcNasCopyCleanupCommandLedger.Operation.PAUSE, 0));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.commandId()).isEqualTo(paused.commandId());
        assertThat(fixture.jdbc().queryForObject("SELECT row_version FROM data_nas_copy_cleanup_plans", Long.class)).isEqualTo(3);
        var receipt = fixture.transactions().execute(status -> fixture.ledger().finish(admitted.lease()));
        assertThat(receipt.planStatus()).isEqualTo("PAUSED");
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(admitted.lease())).isEqualTo("{}");
        assertThat(admitted.lease().toString()).isEqualTo("NasCopyCleanupCommandLease[redacted]");
    }

    @Test
    void pausePersistsItsOwnSafeReceiptInsteadOfDependingOnFuturePlanState() {
        var fixture = fixture();
        var paused = fixture.transactions().execute(status -> fixture.ledger().begin(fixture.plan(), 7,
            IDEMPOTENCY, REQUEST, MANIFEST, 1, JdbcNasCopyCleanupCommandLedger.Operation.PAUSE, 0));
        assertThat(fixture.jdbc().queryForObject("SELECT safe_receipt_json FROM data_nas_copy_cleanup_commands WHERE id=?",
            String.class, paused.commandId())).isNotNull().contains("PAUSED", "rowVersion").doesNotContain("token", "bucket");
    }

    private static Fixture fixture() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:ncc-command-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("""
            CREATE TABLE data_nas_copy_cleanup_plans(
              plan_handle CHAR(40) PRIMARY KEY, requested_by BIGINT, manifest_digest CHAR(64),
              status VARCHAR(32), row_version BIGINT, expires_at TIMESTAMP(6),
              execution_command_id BIGINT, execution_epoch BIGINT DEFAULT 0,
              execution_token_digest CHAR(64), execution_lease_expires_at TIMESTAMP(6))
            """);
        jdbc.execute("""
            CREATE TABLE data_nas_copy_cleanup_commands(
              id BIGINT AUTO_INCREMENT PRIMARY KEY, plan_handle CHAR(40), requested_by BIGINT,
              idempotency_digest CHAR(64), request_digest CHAR(64), operation VARCHAR(16),
              status VARCHAR(16), safe_receipt_json JSON, created_at TIMESTAMP(6), completed_at TIMESTAMP(6),
              UNIQUE(plan_handle,requested_by,idempotency_digest))
            """);
        jdbc.execute("CREATE TABLE data_nas_copy_cleanup_items(plan_handle CHAR(40),item_sequence INT,status VARCHAR(24))");
        String plan = "ncp_" + UUID.randomUUID();
        jdbc.update("""
            INSERT INTO data_nas_copy_cleanup_plans(plan_handle,requested_by,manifest_digest,status,row_version,expires_at)
            VALUES (?,7,?,'DRAFT',1,?)
            """, plan, MANIFEST, java.sql.Timestamp.from(NOW.plusSeconds(3600)));
        jdbc.update("INSERT INTO data_nas_copy_cleanup_items VALUES (?,1,'READY'),(?,2,'READY')", plan, plan);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return new Fixture(jdbc, transactions,
            new JdbcNasCopyCleanupCommandLedger(new NamedParameterJdbcTemplate(source), Clock.fixed(NOW, ZoneOffset.UTC)), plan);
    }

    private record Fixture(JdbcTemplate jdbc, TransactionTemplate transactions,
        JdbcNasCopyCleanupCommandLedger ledger, String plan) { }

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
