package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Lease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupItemLedger.ItemLease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Observation;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.State;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Target;
import java.sql.Connection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionTemplate;

/** Orchestration unit test: real H2 transaction manager; ledger, NAS proof and object I/O are doubles. */
class NasCopyCleanupItemExecutorTest {
    @TempDir Path temporary;

    @Test
    void requiredSqlAdmissionRunsInTheSameReadCommittedTransactionAndRejectionCallsNoLedger() {
        var f = new Fixture();
        var admissionCalls = new AtomicInteger();
        java.util.function.Consumer<Lease> admission = command -> {
            try { assertReadCommitted(f.ds); }
            catch (Exception failure) { throw new AssertionError(failure); }
            assertThat(command).isSameAs(f.command);
            admissionCalls.incrementAndGet();
            throw new com.zhuoyu.delivery.shared.exception.BusinessException("UNSAFE_PRIVATE_CODE",
                "secret=/private/source", org.springframework.http.HttpStatus.FORBIDDEN);
        };
        var executor = new NasCopyCleanupItemExecutor(f.ds, f.ledger, f.objects, f.factory,
            admission::accept, f.clock);

        var receipt = executor.executeReady(f.command, f.item, 1, f.target);

        assertThat(admissionCalls.get()).isEqualTo(1);
        assertThat(receipt.outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        assertThat(receipt.reasonCode()).isEqualTo("NAS_COPY_EXECUTION_REJECTED");
        assertThat(receipt.toString()).doesNotContain("UNSAFE_PRIVATE_CODE", "secret", "/private/source");
        verifyNoInteractions(f.ledger);
        verify(f.objects, never()).inspect(any());
        verify(f.objects, never()).deleteExact(any(), any());
        assertOutsideSql(f.ds);
    }

    @Test
    void bothPermitCallbacksRehashOutsideSqlAndUseTheLatestLeaseInRealReadCommittedTransactions() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:item-executor-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var ledger = mock(JdbcNasCopyCleanupItemLedger.class);
        // Explicit SQL admission test double; production has no default/no-op constructor.
        var admission = mock(NasCopyCleanupItemExecutor.SqlAdmission.class);
        doAnswer(call -> { assertReadCommitted(ds); return null; }).when(admission).require(any());
        var objects = mock(NasCopyCleanupObjectPort.class);
        var proof = mock(VerifiedNasProof.class);
        var command = mock(Lease.class);
        var prepared = mock(ItemLease.class);
        var admitted = mock(ItemLease.class);
        var now = Instant.parse("2026-11-03T00:00:00Z");
        var clock = Clock.fixed(now, ZoneOffset.UTC);
        var target = new Target(31, "MINIO", "isolated-test", "private/synthetic.bin", "v1",
            "synthetic-etag", "a".repeat(64), 4);
        var provider = "b".repeat(64);
        var item = "nci_2b48f8ca-d036-4b76-b3ac-2ef280676eab";
        var plan = "ncp_14b62944-0fab-4f77-a9f4-2a0fd2eeb749";
        var present = new Observation(target, State.PRESENT_EXACT, provider, now);
        var absent = new Observation(target, State.ABSENT_EXACT, provider, now);
        var rehashes = new AtomicInteger();
        var inspections = new AtomicInteger();
        when(command.plan()).thenReturn(plan);
        when(command.expires()).thenReturn(now.plusSeconds(300));
        for (var claim : new ItemLease[] {prepared, admitted}) {
            when(claim.itemHandle()).thenReturn(item);
            when(claim.target()).thenReturn(target);
            when(claim.expiresAt()).thenReturn(now.plusSeconds(300));
        }
        when(prepared.rowVersion()).thenReturn(2L);
        when(admitted.rowVersion()).thenReturn(3L);
        when(objects.configurationDigest()).thenAnswer(call -> {
            assertOutsideSql(ds);
            return provider;
        });
        doAnswer(call -> {
            assertOutsideSql(ds);
            rehashes.incrementAndGet();
            return null;
        }).when(proof).requireCurrentSource();
        doAnswer(call -> { assertOutsideSql(ds); return null; }).when(proof).close();
        when(ledger.prepareDelete(command, item, 1, target, provider, proof)).thenAnswer(call -> {
            assertReadCommitted(ds);
            assertThat(rehashes.get()).isEqualTo(1);
            return prepared;
        });
        when(objects.inspect(target)).thenAnswer(call -> {
            assertOutsideSql(ds);
            return inspections.getAndIncrement() == 0 ? present : absent;
        });
        when(ledger.admitDelete(command, prepared, proof, provider, present)).thenAnswer(call -> {
            assertReadCommitted(ds);
            assertThat(rehashes.get()).isEqualTo(3);
            return admitted;
        });
        when(ledger.admitDelete(command, admitted, proof, provider, present)).thenAnswer(call -> {
            assertReadCommitted(ds);
            assertThat(rehashes.get()).isEqualTo(4);
            return admitted;
        });
        doAnswer(call -> {
            assertOutsideSql(ds);
            NasCopyCleanupObjectPort.DeletePermit permit = call.getArgument(1);
            permit.check(target);
            assertOutsideSql(ds);
            permit.begin(target);
            assertOutsideSql(ds);
            return null;
        }).when(objects).deleteExact(eq(target), any());
        doAnswer(call -> {
            assertReadCommitted(ds);
            assertThat(rehashes.get()).isEqualTo(5);
            return null;
        }).when(ledger).confirmAbsent(command, admitted, proof, provider, absent);

        var executor = new NasCopyCleanupItemExecutor(ds, ledger, objects, (planHandle, itemHandle) -> {
            assertOutsideSql(ds);
            assertThat(planHandle).isEqualTo(plan);
            assertThat(itemHandle).isEqualTo(item);
            return proof;
        }, admission, clock);
        var receipt = executor.executeReady(command, item, 1, target);

        assertThat(receipt.itemHandle()).isEqualTo(item);
        assertThat(receipt.outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.ABSENT_CONFIRMED);
        assertThat(inspections.get()).isEqualTo(2);
        assertThat(rehashes.get()).isEqualTo(5);
        verify(ledger).admitDelete(command, prepared, proof, provider, present);
        verify(ledger).admitDelete(command, admitted, proof, provider, present);
        verify(ledger).confirmAbsent(command, admitted, proof, provider, absent);
        verify(ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
        verify(proof).close();
        assertOutsideSql(ds);
    }

    @Test
    void recoveryInspectsAbsenceAndConfirmsWithoutAnyDeleteOrNewIntent() {
        var f = new Fixture();
        when(f.objects.inspect(f.target)).thenAnswer(call -> { assertOutsideSql(f.ds); return f.absent(); });
        var receipt = f.executor.recoverIntent(f.command, f.item, 1, f.target);
        assertThat(receipt.outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.ABSENT_CONFIRMED);
        verify(f.ledger).recover(f.command, f.item, 1, f.target, f.provider, f.proof);
        verify(f.ledger).confirmAbsent(eq(f.command), same(f.prepared), same(f.proof), eq(f.provider), any());
        verify(f.ledger, never()).prepareDelete(any(), anyString(), anyLong(), any(), anyString(), any());
        verify(f.ledger, never()).admitDelete(any(), any(), any(), anyString(), any());
        verify(f.objects, never()).deleteExact(any(), any());
    }

    @Test
    void changedBytesWithIdenticalSizeAndMtimeAreRehashedAfterInspectAndRetained() throws Exception {
        var f = new Fixture();
        Path source = temporary.resolve("synthetic-source.bin");
        Files.write(source, new byte[] {1, 2, 3, 4});
        var mtime = FileTime.from(f.clock.instant());
        Files.setLastModifiedTime(source, mtime);
        var expected = contentHash(source);
        var reads = new AtomicInteger();
        doAnswer(call -> {
            assertOutsideSql(f.ds);
            reads.incrementAndGet();
            NasCopyCleanupPolicy.require(expected.equals(contentHash(source)), "NAS_COPY_SOURCE_CHANGED");
            return null;
        }).when(f.proof).requireCurrentSource();
        when(f.objects.inspect(f.target)).thenAnswer(call -> {
            assertOutsideSql(f.ds);
            Files.write(source, new byte[] {4, 3, 2, 1});
            Files.setLastModifiedTime(source, mtime);
            return f.present();
        });
        var receipt = f.ready();
        assertThat(Files.size(source)).isEqualTo(4);
        assertThat(Files.getLastModifiedTime(source)).isEqualTo(mtime);
        assertThat(reads.get()).isGreaterThanOrEqualTo(2);
        assertThat(receipt.outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        assertThat(receipt.reasonCode()).isEqualTo("NAS_COPY_SOURCE_CHANGED");
        verify(f.objects, never()).deleteExact(any(), any());
        verify(f.ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
        verify(f.ledger, never()).confirmAbsent(any(), any(), any(), anyString(), any());
    }

    @Test
    void deleteExceptionRecordsUnknownOnlyAfterCommitAndNeverExposesItsMessage() {
        var f = new Fixture();
        f.failDelete("secret-password=/private/nas/locator");
        var receipt = f.ready();
        assertThat(receipt.outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.OUTCOME_UNKNOWN_RECORDED);
        assertThat(receipt.reasonCode()).isEqualTo("NAS_COPY_EXECUTION_REJECTED");
        assertThat(receipt.toString()).doesNotContain("secret", "/private", f.provider, "synthetic-etag");
        verify(f.ledger).outcomeUnknown(f.command, f.admitted, f.proof, f.provider);
        verify(f.ledger, never()).confirmAbsent(any(), any(), any(), anyString(), any());
        assertThat(f.physicalDeletes.get()).isEqualTo(1);
    }

    @Test
    void unknownRecordingFailureRequiresReadbackWithoutClaimingItWasPersisted() {
        var f = new Fixture();
        f.failDelete("private uncertain response");
        when(f.ledger.outcomeUnknown(any(), any(), any(), anyString())).thenAnswer(call -> {
            assertReadCommitted(f.ds);
            throw NasCopyCleanupPolicy.rejected("NAS_COPY_ITEM_LEASE_LOST");
        });
        assertThat(f.ready().outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        verify(f.ledger, times(1)).outcomeUnknown(any(), any(), any(), anyString());
        verify(f.objects, times(1)).deleteExact(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"NAS_COPY_PLAN_PAUSED", "NAS_COPY_PERMISSION_DENIED", "NAS_COPY_ITEM_LEASE_LOST"})
    void secondCallbackPauseRevokeOrLossNeverReachesPhysicalDelete(String rejection) {
        var f = new Fixture();
        when(f.ledger.admitDelete(eq(f.command), same(f.admitted), same(f.proof), eq(f.provider), any()))
            .thenAnswer(call -> { assertReadCommitted(f.ds); throw NasCopyCleanupPolicy.rejected(rejection); });
        if (!rejection.equals("NAS_COPY_PLAN_PAUSED"))
            when(f.ledger.outcomeUnknown(any(), any(), any(), anyString()))
                .thenAnswer(call -> { assertReadCommitted(f.ds); throw NasCopyCleanupPolicy.rejected(rejection); });
        var receipt = f.ready();
        assertThat(f.physicalDeletes.get()).isZero();
        assertThat(receipt.outcome()).isEqualTo(rejection.equals("NAS_COPY_PLAN_PAUSED")
            ? NasCopyCleanupItemExecutor.Outcome.OUTCOME_UNKNOWN_RECORDED
            : NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        verify(f.ledger).admitDelete(eq(f.command), same(f.prepared), same(f.proof), eq(f.provider), any());
        verify(f.ledger).admitDelete(eq(f.command), same(f.admitted), same(f.proof), eq(f.provider), any());
    }

    @Test
    void commandExpiresBetweenCallbacksSoNoPhysicalDeleteAndNoLaterStateWrite() {
        var f = new Fixture();
        doAnswer(call -> {
            assertOutsideSql(f.ds);
            NasCopyCleanupObjectPort.DeletePermit permit = call.getArgument(1);
            permit.check(f.target);
            f.clock.now = f.clock.now.plusSeconds(300);
            permit.begin(f.target);
            f.physicalDeletes.incrementAndGet();
            return null;
        }).when(f.objects).deleteExact(any(), any());
        assertThat(f.ready().outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        assertThat(f.physicalDeletes.get()).isZero();
        verify(f.ledger, times(1)).admitDelete(any(), any(), any(), anyString(), any());
        verify(f.ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
        verify(f.ledger, never()).confirmAbsent(any(), any(), any(), anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AFTER_INSPECT", "BEFORE_CHECK", "BEFORE_BEGIN", "AFTER_DELETE"})
    void providerDriftIsRejectedAtEveryExternalBoundary(String stage) {
        var f = new Fixture();
        if (stage.equals("AFTER_INSPECT")) when(f.objects.inspect(f.target)).thenAnswer(call -> {
            assertOutsideSql(f.ds);
            f.digest.set("c".repeat(64));
            return f.present();
        });
        doAnswer(call -> {
            assertOutsideSql(f.ds);
            NasCopyCleanupObjectPort.DeletePermit permit = call.getArgument(1);
            if (stage.equals("BEFORE_CHECK")) f.digest.set("c".repeat(64));
            permit.check(f.target);
            if (stage.equals("BEFORE_BEGIN")) f.digest.set("c".repeat(64));
            permit.begin(f.target);
            f.physicalDeletes.incrementAndGet();
            if (stage.equals("AFTER_DELETE")) f.digest.set("c".repeat(64));
            return null;
        }).when(f.objects).deleteExact(any(), any());
        assertThat(f.ready().outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        assertThat(f.physicalDeletes.get()).isEqualTo(stage.equals("AFTER_DELETE") ? 1 : 0);
        verify(f.ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
        verify(f.ledger, never()).confirmAbsent(any(), any(), any(), anyString(), any());
    }

    @Test
    void successfulFinalizationThenCloseFailureOnlyRequiresReadbackWithNoCompensation() {
        var f = new Fixture();
        doThrow(new IllegalStateException("secret-path/password")).when(f.proof).close();
        var receipt = f.ready();
        assertThat(receipt.outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        assertThat(receipt.reasonCode()).isEqualTo("NAS_COPY_EXECUTION_CLOSE_FAILED");
        verify(f.ledger, times(1)).confirmAbsent(any(), any(), any(), anyString(), any());
        verify(f.ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
        verify(f.objects, times(1)).deleteExact(any(), any());
        verify(f.objects, times(2)).inspect(any());
    }

    @Test
    void actualCommitThenLostAcknowledgmentDoesNotPretendNoIntentOrAttemptSdk() {
        var f = new Fixture();
        var jdbc = new JdbcTemplate(f.ds);
        jdbc.execute("CREATE TABLE committed_intent(id INT PRIMARY KEY)");
        when(f.ledger.prepareDelete(any(), anyString(), anyLong(), any(), anyString(), any())).thenAnswer(call -> {
            assertReadCommitted(f.ds);
            jdbc.update("INSERT INTO committed_intent VALUES(1)");
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("private lost commit reply"); }
            });
            return f.prepared;
        });
        assertThat(f.ready().outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM committed_intent", Integer.class)).isEqualTo(1);
        verify(f.objects, never()).inspect(any());
        verify(f.objects, never()).deleteExact(any(), any());
        verify(f.ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
    }

    @Test
    void existingCallerTransactionIsRejectedWithoutSuspensionOrAnyNasSdkAccess() {
        var f = new Fixture();
        var outer = new TransactionTemplate(new DataSourceTransactionManager(f.ds));
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(status -> assertThatThrownBy(f::ready)
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_IO_TRANSACTION_FORBIDDEN"));
        verifyNoInteractions(f.factory, f.proof, f.objects, f.ledger, f.admission);
    }

    @Test
    void untrustedNullErrorCodeIsStillReducedToAFixedSafeRejection() {
        var f = new Fixture();
        when(f.objects.configurationDigest()).thenThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
            null, "private-password=/private/nas/source", org.springframework.http.HttpStatus.CONFLICT));
        assertThatThrownBy(f::ready).hasFieldOrPropertyWithValue("code", "NAS_COPY_EXECUTION_REJECTED")
            .hasMessageNotContaining("private-password").hasMessageNotContaining("/private/nas/source");
        verifyNoInteractions(f.factory, f.ledger, f.proof);
    }

    @ParameterizedTest
    @ValueSource(strings = {"READY", "RECOVER", "UNKNOWN"})
    void everyLedgerStepIsImmediatelyPrecededByAdmissionOnTheIdenticalConnection(String flow) {
        var f = new Fixture();
        if (flow.equals("RECOVER")) when(f.objects.inspect(f.target)).thenReturn(f.absent());
        if (flow.equals("UNKNOWN")) f.failDelete("private lost SDK response");
        var result = flow.equals("RECOVER")
            ? f.executor.recoverIntent(f.command, f.item, 1, f.target) : f.ready();
        assertThat(result.outcome()).isEqualTo(flow.equals("UNKNOWN")
            ? NasCopyCleanupItemExecutor.Outcome.OUTCOME_UNKNOWN_RECORDED
            : NasCopyCleanupItemExecutor.Outcome.ABSENT_CONFIRMED);
        var order = inOrder(f.admission, f.ledger);
        order.verify(f.admission).require(f.command);
        if (flow.equals("RECOVER")) {
            order.verify(f.ledger).recover(f.command, f.item, 1, f.target, f.provider, f.proof);
        } else {
            order.verify(f.ledger).prepareDelete(f.command, f.item, 1, f.target, f.provider, f.proof);
            order.verify(f.admission).require(f.command);
            order.verify(f.ledger).admitDelete(eq(f.command), same(f.prepared), same(f.proof), eq(f.provider), any());
            order.verify(f.admission).require(f.command);
            order.verify(f.ledger).admitDelete(eq(f.command), same(f.admitted), same(f.proof), eq(f.provider), any());
        }
        order.verify(f.admission).require(f.command);
        if (flow.equals("UNKNOWN")) order.verify(f.ledger).outcomeUnknown(f.command, f.admitted, f.proof, f.provider);
        else order.verify(f.ledger).confirmAbsent(eq(f.command),
            same(flow.equals("RECOVER") ? f.prepared : f.admitted), same(f.proof), eq(f.provider), any());
        order.verifyNoMoreInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PREPARE", "RECOVER", "ADMIT", "UNKNOWN", "CONFIRM"})
    void admissionDenialAtEachStepNeverInvokesThatLedgerAction(String step) {
        var f = new Fixture();
        var calls = new AtomicInteger();
        int denyAt = switch (step) { case "PREPARE", "RECOVER" -> 1; case "ADMIT" -> 2; default -> 4; };
        doAnswer(call -> {
            f.recordAdmissionConnection();
            if (calls.incrementAndGet() >= denyAt)
                throw new IllegalStateException("private permission error: /nas/secret");
            return null;
        }).when(f.admission).require(f.command);
        if (step.equals("UNKNOWN")) f.failDelete("private SDK failure");
        var result = step.equals("RECOVER")
            ? f.executor.recoverIntent(f.command, f.item, 1, f.target) : f.ready();
        assertThat(result.outcome()).isEqualTo(NasCopyCleanupItemExecutor.Outcome.RELOAD_REQUIRED);
        assertThat(result.reasonCode()).isEqualTo(step.equals("ADMIT")
            ? "NAS_COPY_DELETE_ADMISSION_REJECTED" : "NAS_COPY_EXECUTION_REJECTED");
        assertThat(result.toString()).doesNotContain("private", "/nas/secret");
        switch (step) {
            case "PREPARE", "RECOVER" -> verifyNoInteractions(f.ledger);
            case "ADMIT" -> {
                verify(f.ledger, never()).admitDelete(any(), any(), any(), anyString(), any());
                verify(f.ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
                assertThat(f.physicalDeletes.get()).isZero();
            }
            case "UNKNOWN" -> verify(f.ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
            case "CONFIRM" -> {
                verify(f.ledger, never()).confirmAbsent(any(), any(), any(), anyString(), any());
                verify(f.ledger, never()).outcomeUnknown(any(), any(), any(), anyString());
            }
        }
    }

    @Test
    void productionConstructionCannotOmitOrNullTheSqlAdmission() {
        var f = new Fixture();
        assertThat(NasCopyCleanupItemExecutor.class.getDeclaredConstructors()).hasSize(1);
        assertThat(NasCopyCleanupItemExecutor.class.getDeclaredConstructors()[0].getParameterCount()).isEqualTo(6);
        assertThatThrownBy(() -> new NasCopyCleanupItemExecutor(f.ds, f.ledger, f.objects, f.factory, null, f.clock))
            .isInstanceOf(NullPointerException.class);
    }

    private static String contentHash(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    private static final class Fixture {
        final DataSource ds = new DriverManagerDataSource("jdbc:h2:mem:item-executor-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        final JdbcNasCopyCleanupItemLedger ledger = mock(JdbcNasCopyCleanupItemLedger.class);
        final NasCopyCleanupObjectPort objects = mock(NasCopyCleanupObjectPort.class);
        final VerifiedNasProof proof = mock(VerifiedNasProof.class);
        final NasCopyCleanupItemExecutor.ProofFactory factory = mock(NasCopyCleanupItemExecutor.ProofFactory.class);
        // The real application supplies Access; this fixture explicitly checks transaction/order only.
        final NasCopyCleanupItemExecutor.SqlAdmission admission = mock(NasCopyCleanupItemExecutor.SqlAdmission.class);
        final AtomicReference<Connection> admissionConnection = new AtomicReference<>();
        final Lease command = mock(Lease.class);
        final ItemLease prepared = mock(ItemLease.class), admitted = mock(ItemLease.class);
        final MutableClock clock = new MutableClock();
        final Target target = new Target(31, "MINIO", "isolated-test", "private/synthetic.bin", "v1",
            "synthetic-etag", "a".repeat(64), 4);
        final String provider = "b".repeat(64), item = "nci_2b48f8ca-d036-4b76-b3ac-2ef280676eab";
        final String plan = "ncp_14b62944-0fab-4f77-a9f4-2a0fd2eeb749";
        final AtomicReference<String> digest = new AtomicReference<>(provider);
        final AtomicInteger inspections = new AtomicInteger(), admissions = new AtomicInteger();
        final AtomicInteger physicalDeletes = new AtomicInteger();
        final NasCopyCleanupItemExecutor executor;

        Fixture() {
            when(command.plan()).thenReturn(plan);
            when(command.expires()).thenReturn(clock.instant().plusSeconds(300));
            for (var claim : new ItemLease[] {prepared, admitted}) {
                when(claim.itemHandle()).thenReturn(item);
                when(claim.target()).thenReturn(target);
                when(claim.expiresAt()).thenReturn(clock.instant().plusSeconds(300));
            }
            when(prepared.rowVersion()).thenReturn(2L);
            when(admitted.rowVersion()).thenReturn(3L);
            when(objects.configurationDigest()).thenAnswer(call -> { assertOutsideSql(ds); return digest.get(); });
            when(factory.prove(plan, item)).thenAnswer(call -> { assertOutsideSql(ds); return proof; });
            doAnswer(call -> {
                assertThat((Lease) call.getArgument(0)).isSameAs(command);
                recordAdmissionConnection();
                return null;
            }).when(admission).require(command);
            doAnswer(call -> { assertOutsideSql(ds); return null; }).when(proof).requireCurrentSource();
            doAnswer(call -> { assertOutsideSql(ds); return null; }).when(proof).close();
            when(ledger.prepareDelete(command, item, 1, target, provider, proof))
                .thenAnswer(call -> { requireAdmittedConnection(); return prepared; });
            when(ledger.recover(command, item, 1, target, provider, proof))
                .thenAnswer(call -> { requireAdmittedConnection(); return prepared; });
            when(ledger.admitDelete(eq(command), any(), eq(proof), eq(provider), any())).thenAnswer(call -> {
                requireAdmittedConnection();
                assertThat((ItemLease) call.getArgument(1)).isSameAs(admissions.getAndIncrement() == 0 ? prepared : admitted);
                return admitted;
            });
            when(ledger.outcomeUnknown(eq(command), any(), eq(proof), eq(provider)))
                .thenAnswer(call -> { requireAdmittedConnection(); return admitted; });
            doAnswer(call -> { requireAdmittedConnection(); return null; })
                .when(ledger).confirmAbsent(eq(command), any(), eq(proof), eq(provider), any());
            when(objects.inspect(target)).thenAnswer(call -> {
                assertOutsideSql(ds);
                return inspections.getAndIncrement() == 0 ? present() : absent();
            });
            doAnswer(call -> {
                assertOutsideSql(ds);
                NasCopyCleanupObjectPort.DeletePermit permit = call.getArgument(1);
                permit.check(target);
                permit.begin(target);
                physicalDeletes.incrementAndGet();
                return null;
            }).when(objects).deleteExact(eq(target), any());
            executor = new NasCopyCleanupItemExecutor(ds, ledger, objects, factory, admission, clock);
        }
        void recordAdmissionConnection() throws Exception {
            assertReadCommitted(ds);
            var connection = DataSourceUtils.getConnection(ds);
            admissionConnection.set(connection);
            DataSourceUtils.releaseConnection(connection, ds);
        }
        void requireAdmittedConnection() throws Exception {
            assertReadCommitted(ds);
            var connection = DataSourceUtils.getConnection(ds);
            try { assertThat(connection).isSameAs(admissionConnection.get()); }
            finally { DataSourceUtils.releaseConnection(connection, ds); }
        }
        NasCopyCleanupItemExecutor.Receipt ready() { return executor.executeReady(command, item, 1, target); }
        Observation present() { return new Observation(target, State.PRESENT_EXACT, provider, clock.instant()); }
        Observation absent() { return new Observation(target, State.ABSENT_EXACT, provider, clock.instant()); }
        void failDelete(String message) {
            doAnswer(call -> {
                assertOutsideSql(ds);
                NasCopyCleanupObjectPort.DeletePermit permit = call.getArgument(1);
                permit.check(target);
                permit.begin(target);
                physicalDeletes.incrementAndGet();
                throw new IllegalStateException(message);
            }).when(objects).deleteExact(eq(target), any());
        }
    }

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-03T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static void assertOutsideSql(DataSource ds) {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(TransactionSynchronizationManager.hasResource(ds)).isFalse();
    }

    private static void assertReadCommitted(DataSource ds) throws Exception {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
        assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
            .isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var connection = DataSourceUtils.getConnection(ds);
        try {
            assertThat(connection.getAutoCommit()).isFalse();
            assertThat(connection.isReadOnly()).isFalse();
            assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
        } finally {
            DataSourceUtils.releaseConnection(connection, ds);
        }
    }
}
