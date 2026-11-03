package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import java.sql.Timestamp;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;

/** Actual H2/Access/CommandLedger/Reader; account services and external I/O are explicit doubles. */
class NasCopyCleanupCommandApplicationTest {
    @Test
    void executeCompletesRetainedOnlyScopeWithoutInventingAnExactTarget() {
        try (var f = new Fixture(FileWorkGate.Mode.OPEN)) {
            f.item("RETAINED");
            var result = f.execute(1);
            assertThat(result.outcome()).isEqualTo(NasCopyCleanupCommandApplication.Outcome.PERSISTED);
            assertThat(result.command().receipt().planStatus()).isEqualTo("COMPLETED_WITH_ISSUES");
            assertThat(result.command().receipt().retainedItems()).isEqualTo(1);
            assertThat(f.sql.queryForList("SELECT phase FROM owned_audit", String.class))
                .containsExactly("STARTED", "COMPLETED");
            verifyNoInteractions(f.objects, f.verifier);
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"FAILED", "READY"})
    void retryWithoutRecoverableOriginalIntentNeverChoosesReadyOrCreatesAnIntent(String state) {
        try (var f = new Fixture(FileWorkGate.Mode.OPEN)) {
            f.item(state);
            assertThatThrownBy(() -> f.app.retry(41, 7, f.plan, "b".repeat(64), "a".repeat(64), 1, 1))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_RECOVERY_INTENT_REQUIRED");
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class)).isZero();
            assertThat(f.sql.queryForObject("SELECT row_version FROM data_nas_copy_cleanup_plans", Long.class)).isEqualTo(1);
            assertThat(f.sql.queryForObject("SELECT intent_digest FROM data_nas_copy_cleanup_items", String.class)).isNull();
            verifyNoInteractions(f.objects, f.verifier);
        }
    }

    @Test
    void uncertainStartCommitOnlyReadsBackAndReplayOfRunningOrFailedNeverFinishes() {
        try (var f = new Fixture(FileWorkGate.Mode.OPEN)) {
            f.item("RETAINED"); f.failAfterCommit = true;
            var uncertain = f.execute(1);
            assertThat(uncertain.outcome()).isEqualTo(NasCopyCleanupCommandApplication.Outcome.RELOAD_REQUIRED);
            assertThat(uncertain.command().status()).isEqualTo("RUNNING");
            assertThat(uncertain.command().receipt()).isNull();
            f.failAfterCommit = false;
            assertThat(f.execute(1).command().status()).isEqualTo("RUNNING");
            f.sql.update("UPDATE data_nas_copy_cleanup_commands SET status='FAILED'");
            f.sql.update("UPDATE data_nas_copy_cleanup_plans SET execution_command_id=NULL,execution_token_digest=NULL,"
                + "execution_lease_expires_at=NULL,status='DRAFT'");
            assertThat(f.execute(1).command().status()).isEqualTo("FAILED");
            assertThat(f.sql.queryForList("SELECT phase FROM owned_audit", String.class)).containsExactly("STARTED");
            verifyNoInteractions(f.objects, f.verifier);
        }
    }

    @Test
    void batchBoundsAndAnOuterForeignTransactionCannotStartWork() {
        try (var f = new Fixture(FileWorkGate.Mode.OPEN)) {
            clearInvocations(f.source, f.roles, f.projects, f.locks);
            assertThatThrownBy(() -> f.execute(0)).hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_INVALID");
            assertThatThrownBy(() -> f.execute(11)).hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_INVALID");
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try { assertThatThrownBy(f::pause).hasFieldOrPropertyWithValue("code", "NAS_COPY_IO_TRANSACTION_FORBIDDEN"); }
            finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
            verifyNoInteractions(f.source, f.roles, f.projects, f.locks, f.objects, f.verifier);
        }
    }

    @Test
    void pauseCommitsItsAuditAndReplaysTheOriginalReceiptAfterThePlanChanges() {
        try (var f = new Fixture(FileWorkGate.Mode.OPEN)) {
            var first = f.pause();
            assertThat(first.outcome()).isEqualTo(NasCopyCleanupCommandApplication.Outcome.PERSISTED);
            assertThat(first.command().receipt().planStatus()).isEqualTo("PAUSED");
            assertThat(first.command().receipt().rowVersion()).isEqualTo(2);
            f.sql.update("UPDATE data_nas_copy_cleanup_plans SET status='DRAFT',row_version=9");
            assertThat(f.pause().command()).isEqualTo(first.command());
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM owned_audit", Long.class)).isEqualTo(1);
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class)).isEqualTo(1);
            verifyNoInteractions(f.objects, f.verifier);
            assertThat(f.gate.snapshot().activeWork()).isZero();
        }
    }

    @ParameterizedTest
    @EnumSource(value = FileWorkGate.Mode.class, names = {"DRAINING", "QUIESCENT", "RECOVERY_REQUIRED"})
    void closedGateRejectsBeforeAnySqlAuthorizationOrExternalOperation(FileWorkGate.Mode mode) {
        try (var f = new Fixture(mode)) {
            clearInvocations(f.source, f.roles, f.projects, f.locks);
            assertThatThrownBy(f::pause).hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
            assertThatThrownBy(() -> f.app.execute(41, 7, f.plan, "b".repeat(64), "a".repeat(64), 1, 1))
                .hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
            assertThatThrownBy(() -> f.app.retry(41, 7, f.plan, "b".repeat(64), "a".repeat(64), 1, 1))
                .hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
            verifyNoInteractions(f.source, f.roles, f.projects, f.locks, f.objects, f.verifier);
        }
    }

    @Test
    void commandAndPlanMutationRollBackWhenTheSameTransactionAuditFails() {
        try (var f = new Fixture(FileWorkGate.Mode.OPEN)) {
            f.failAudit = true;
            assertThatThrownBy(f::pause).hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_UNAVAILABLE");
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands", Long.class)).isZero();
            assertThat(f.sql.queryForObject("SELECT row_version FROM data_nas_copy_cleanup_plans", Long.class)).isEqualTo(1);
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM owned_audit", Long.class)).isZero();
            verifyNoInteractions(f.objects, f.verifier);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final DriverManagerDataSource source;
        final java.sql.Connection keepAlive;
        final JdbcTemplate sql;
        final FileWorkGate gate;
        final SystemRoleApplicationService roles = mock(SystemRoleApplicationService.class);
        final ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        final AuthorizationMutationLockService locks = mock(AuthorizationMutationLockService.class);
        final NasGenerationContentSafetyVerifier verifier = mock(NasGenerationContentSafetyVerifier.class);
        final NasCopyCleanupObjectPort objects = mock(NasCopyCleanupObjectPort.class);
        final NasCopyCleanupCommandApplication app;
        final String plan = "ncp_" + UUID.randomUUID();
        boolean failAudit, failAfterCommit;
        Fixture(FileWorkGate.Mode mode) {
            try {
                source = spy(new DriverManagerDataSource("jdbc:h2:mem:cleanup-app-" + UUID.randomUUID()
                    + ";MODE=MySQL", "sa", ""));
                keepAlive = source.getConnection();
                sql = new JdbcTemplate(source);
                sql.execute("""
                    CREATE TABLE data_nas_copy_cleanup_plans(plan_handle CHAR(40) PRIMARY KEY,project_id BIGINT,
                      requested_by BIGINT,manifest_digest CHAR(64),status VARCHAR(32),row_version BIGINT,
                      expires_at TIMESTAMP(6),execution_command_id BIGINT,execution_epoch BIGINT DEFAULT 0,
                      execution_token_digest CHAR(64),execution_lease_expires_at TIMESTAMP(6))
                    """);
                sql.execute("""
                    CREATE TABLE data_nas_copy_cleanup_commands(id BIGINT AUTO_INCREMENT PRIMARY KEY,
                      plan_handle CHAR(40),requested_by BIGINT,idempotency_digest CHAR(64),request_digest CHAR(64),
                      operation VARCHAR(16),status VARCHAR(16),safe_receipt_json VARCHAR(4096),
                      created_at TIMESTAMP(6),completed_at TIMESTAMP(6),UNIQUE(plan_handle,requested_by,idempotency_digest))
                    """);
                sql.execute("CREATE TABLE owned_audit(phase VARCHAR(32))");
                sql.execute("CREATE TABLE data_file_resources(id BIGINT,project_id BIGINT)");
                sql.execute("CREATE TABLE data_file_source_bindings(id BIGINT,project_id BIGINT,file_id BIGINT)");
                sql.execute("""
                    CREATE TABLE data_nas_copy_cleanup_items(plan_handle CHAR(40),item_sequence INT,status VARCHAR(24),
                      file_id BIGINT,source_binding_id BIGINT,intent_digest CHAR(64),lease_epoch BIGINT,
                      lease_expires_at TIMESTAMP(6))
                    """);
                Instant now = Instant.parse("2026-11-03T04:00:00Z");
                sql.update("INSERT INTO data_nas_copy_cleanup_plans(plan_handle,project_id,requested_by,manifest_digest,"
                    + "status,row_version,expires_at) VALUES(?,41,7,?,'DRAFT',1,?)", plan, "a".repeat(64),
                    Timestamp.from(now.plusSeconds(3600)));
                gate = new FileWorkGate(mode);
                var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
                app = NasCopyCleanupCommandApplication.fromSharedJdbc(new NamedParameterJdbcTemplate(source), properties,
                    roles, projects, locks, verifier, objects, event -> {
                        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                        assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                            .isEqualTo(java.sql.Connection.TRANSACTION_READ_COMMITTED);
                        assertThat(TransactionSynchronizationManager.hasResource(source)).isTrue();
                        verify(locks, atLeastOnce()).lockSuperAdminMutex();
                        verify(roles, atLeastOnce()).requireSuperAdmin(7L);
                        sql.update("INSERT INTO owned_audit VALUES (?)", event.phase());
                        if (failAudit) throw new IllegalStateException("private transport details");
                        if (failAfterCommit) TransactionSynchronizationManager.registerSynchronization(
                            new TransactionSynchronization() {
                                @Override public void afterCommit() { throw new IllegalStateException("unknown commit reply"); }
                            });
                    }, Clock.fixed(now, ZoneOffset.UTC), gate);
            } catch (java.sql.SQLException unavailable) { throw new AssertionError(unavailable); }
        }
        NasCopyCleanupCommandApplication.Result pause() {
            return app.pause(41, 7, plan, "b".repeat(64), "a".repeat(64), 1);
        }
        NasCopyCleanupCommandApplication.Result execute(int limit) {
            return app.execute(41, 7, plan, "b".repeat(64), "a".repeat(64), 1, limit);
        }
        void item(String state) {
            sql.update("INSERT INTO data_nas_copy_cleanup_items(plan_handle,item_sequence,status,lease_epoch) VALUES(?,1,?,0)",
                plan, state);
        }
        @Override public void close() {
            try { keepAlive.close(); } catch (java.sql.SQLException failure) { throw new AssertionError(failure); }
        }
    }
}
