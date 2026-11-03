package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Operation;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Lease;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Bounded synchronous composition. Receipts, intents and leases remain in the existing ledgers. */
final class NasCopyCleanupCommandApplication {
    private final NamedParameterJdbcTemplate jdbc;
    private final DataSource source;
    private final NasCopyCleanupAccess access;
    private final JdbcNasCopyCleanupCommandLedger commands;
    private final JdbcNasCopyCleanupCommandReader reader;
    private final NasCopyCleanupNasProofService proofs;
    private final NasCopyCleanupObjectPort objects;
    private final Audit audit;
    private final Clock clock;
    private final FileWorkGate gate;
    private final TransactionTemplate transaction;

    static NasCopyCleanupCommandApplication fromSharedJdbc(NamedParameterJdbcTemplate jdbc,
        NasCopyCleanupProperties properties, SystemRoleApplicationService roles, ProjectAccessApplicationService projects,
        AuthorizationMutationLockService locks, NasGenerationContentSafetyVerifier verifier,
        NasCopyCleanupObjectPort objects, Audit audit, Clock clock, FileWorkGate gate) {
        return new NasCopyCleanupCommandApplication(jdbc, properties, roles, projects, locks, verifier,
            objects, audit, clock, gate);
    }

    private NasCopyCleanupCommandApplication(NamedParameterJdbcTemplate jdbc, NasCopyCleanupProperties properties,
        SystemRoleApplicationService roles, ProjectAccessApplicationService projects, AuthorizationMutationLockService locks,
        NasGenerationContentSafetyVerifier verifier, NasCopyCleanupObjectPort objects, Audit audit, Clock clock,
        FileWorkGate gate) {
        this.jdbc = Objects.requireNonNull(jdbc);
        source = Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource());
        this.audit = Objects.requireNonNull(audit); this.clock = Objects.requireNonNull(clock);
        this.gate = Objects.requireNonNull(gate);
        access = new NasCopyCleanupAccess(source, properties, roles, projects, locks);
        commands = new JdbcNasCopyCleanupCommandLedger(jdbc, clock);
        reader = new JdbcNasCopyCleanupCommandReader(jdbc);
        proofs = new NasCopyCleanupNasProofService(jdbc, Objects.requireNonNull(verifier));
        var delegate = Objects.requireNonNull(objects);
        this.objects = new NasCopyCleanupObjectPort() {
            public String configurationDigest() { return io(delegate::configurationDigest); }
            public Observation inspect(Target target) { return io(() -> delegate.inspect(target)); }
            public void deleteExact(Target target, DeletePermit permit) {
                io(() -> { delegate.deleteExact(target, permit); return null; });
            }
        };
        var manager = new DataSourceTransactionManager(source); manager.setValidateExistingTransaction(true);
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    Result execute(long projectId, long actorId, String planHandle, String idempotencyDigest,
        String manifestDigest, long expectedRowVersion, int limit) {
        return run(projectId, actorId, planHandle, idempotencyDigest, manifestDigest, expectedRowVersion, limit, Operation.EXECUTE);
    }
    Result retry(long projectId, long actorId, String planHandle, String idempotencyDigest,
        String manifestDigest, long expectedRowVersion, int limit) {
        return run(projectId, actorId, planHandle, idempotencyDigest, manifestDigest, expectedRowVersion, limit, Operation.RETRY);
    }
    Result pause(long projectId, long actorId, String planHandle, String idempotencyDigest,
        String manifestDigest, long expectedRowVersion) {
        return run(projectId, actorId, planHandle, idempotencyDigest, manifestDigest, expectedRowVersion, 0, Operation.PAUSE);
    }

    private Result run(long project, long actor, String plan, String idempotency, String manifest,
        long version, int limit, Operation operation) {
        outsideSql();
        // Gate admission precedes validation, readers, authorization SQL and every external boundary.
        var root = gate.open(FileWorkGate.Kind.CLEANUP);
        try (root) {
            NasCopyCleanupPolicy.require(project > 0 && actor > 0 && version >= 0
                && (operation == Operation.PAUSE ? limit == 0 : limit >= 1 && limit <= 10), "NAS_COPY_COMMAND_INVALID");
            String request = request(project, actor, plan, manifest, version, limit, operation);
            var attempted = new AtomicReference<JdbcNasCopyCleanupCommandLedger.Admission>();
            Start start;
            try {
                start = sql(project, actor, () -> {
                    reader.requireProject(project, plan);
                    var admission = commands.begin(plan, actor, idempotency, request, manifest, version, operation, limit);
                    attempted.set(admission);
                    var work = List.<JdbcNasCopyCleanupCommandReader.Work>of();
                    if (!admission.replayed() && admission.lease() != null) {
                        commands.requireClaimable(admission.lease());
                        work = reader.select(project, admission.lease(), clock.instant());
                    }
                    var stored = reader.read(project, actor, plan, admission.commandId(), request);
                    if (!admission.replayed()) {
                        audit.record(new Event(plan, null, project, actor, admission.commandId(), operation,
                            "STARTED", stored.status(), version + 1));
                        if (admission.lease() != null) commands.requireOwned(admission.lease());
                    }
                    return new Start(admission, work, stored);
                });
            } catch (SqlFailure failure) {
                if (!failure.uncertain) throw NasCopyCleanupPolicy.rejected(failure.code);
                return reload(project, actor, plan, attempted.get(), request);
            }
            if (start.admission.replayed() || operation == Operation.PAUSE)
                return new Result(Outcome.PERSISTED, start.stored);
            Lease lease = start.admission.lease();
            var items = new JdbcNasCopyCleanupItemLedger(jdbc, clock, commands,
                new NasCopyCleanupReferenceInspector(jdbc, clock), access::requireWrite, event ->
                    audit.record(new Event(event.planHandle(), event.itemHandle(), event.projectId(), event.actorId(),
                        event.commandId(), operation, event.event(), event.state(), event.rowVersion())));
            try {
                for (var work : start.work) {
                    // This scope includes proof construction, all SDK calls, and actual descriptor close.
                    try (var child = gate.open(FileWorkGate.Kind.SOURCE_IO)) {
                        var executor = new NasCopyCleanupItemExecutor(source, items, objects, (p, i) -> {
                            NasCopyCleanupPolicy.require(plan.equals(p) && work.itemHandle().equals(i), "NAS_COPY_ITEM_CHANGED");
                            return proofs.prove(project, work.fileId(), work.sourceBindingId(), work.sourceRowVersion(),
                                work.target().sizeBytes(), work.sourceMtimeMillis(), work.target().checksum());
                        }, command -> {
                            try (var check = gate.open(FileWorkGate.Kind.CLEANUP)) {
                                access.requireWrite(project, actor); // First SQL operation in every executor transaction.
                                reader.requireProject(project, command.plan());
                                NasCopyCleanupPolicy.require(command.actor() == actor && command.commandId() == lease.commandId(),
                                    "NAS_COPY_COMMAND_LEASE_LOST");
                            }
                        }, clock);
                        var result = operation == Operation.RETRY
                            ? executor.recoverIntent(lease, work.itemHandle(), work.rowVersion(), work.target())
                            : executor.executeReady(lease, work.itemHandle(), work.rowVersion(), work.target());
                        if (result.outcome() != NasCopyCleanupItemExecutor.Outcome.ABSENT_CONFIRMED)
                            return reload(project, actor, plan, start.admission, request);
                    }
                }
                var completed = sql(project, actor, () -> {
                    var receipt = commands.finish(lease);
                    audit.record(new Event(plan, null, project, actor, lease.commandId(), operation,
                        "COMPLETED", receipt.planStatus(), receipt.rowVersion()));
                    return reader.read(project, actor, plan, lease.commandId(), request);
                });
                return new Result(Outcome.PERSISTED, completed);
            } catch (RuntimeException rejected) {
                // No compensating finish or item write after an uncertain commit, failed close or failed I/O.
                return reload(project, actor, plan, start.admission, request);
            }
        } catch (BusinessException rejected) { throw rejected; }
        catch (RuntimeException unavailable) { return new Result(Outcome.RELOAD_REQUIRED, null); }
    }

    private Result reload(long project, long actor, String plan,
        JdbcNasCopyCleanupCommandLedger.Admission admission, String request) {
        if (admission != null) {
            try { return new Result(Outcome.RELOAD_REQUIRED, sql(project, actor,
                () -> reader.read(project, actor, plan, admission.commandId(), request))); }
            catch (RuntimeException unavailable) { /* Readback is not permission to recreate or compensate. */ }
        }
        return new Result(Outcome.RELOAD_REQUIRED, null);
    }

    private <T> T sql(long project, long actor, Supplier<T> action) {
        outsideSql();
        var returned = new AtomicBoolean();
        try (var child = gate.open(FileWorkGate.Kind.CLEANUP)) {
            try {
                return transaction.execute(status -> {
                    access.requireWrite(project, actor);
                    T result = action.get();
                    access.requireWrite(project, actor);
                    try (var check = gate.open(FileWorkGate.Kind.CLEANUP)) { returned.set(true); }
                    return result;
                });
            } catch (RuntimeException failure) {
                String code = failure instanceof BusinessException business && business.getCode() != null
                    && business.getCode().matches("NAS_COPY_[A-Z_]{1,80}") ? business.getCode() : "NAS_COPY_COMMAND_UNAVAILABLE";
                throw new SqlFailure(code, returned.get() || failure instanceof TransactionException);
            }
        }
    }

    private <T> T io(Supplier<T> action) {
        outsideSql();
        try (var child = gate.open(FileWorkGate.Kind.CLEANUP)) { return action.get(); }
    }
    private void outsideSql() {
        NasCopyCleanupPolicy.require(!TransactionSynchronizationManager.isActualTransactionActive()
            && !TransactionSynchronizationManager.isSynchronizationActive()
            && TransactionSynchronizationManager.getResourceMap().isEmpty(), "NAS_COPY_IO_TRANSACTION_FORBIDDEN");
    }
    private static String request(long project, long actor, String plan, String manifest, long version, int limit,
        Operation operation) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new ObjectMapper()
            .writeValueAsBytes(List.of("nas-copy-command-v1", project, actor, plan, manifest, version, limit, operation.name())))); }
        catch (Exception invalid) { throw NasCopyCleanupPolicy.rejected("NAS_COPY_COMMAND_INVALID"); }
    }
    private record Start(JdbcNasCopyCleanupCommandLedger.Admission admission,
        List<JdbcNasCopyCleanupCommandReader.Work> work, JdbcNasCopyCleanupCommandReader.Stored stored) { }
    private static final class SqlFailure extends RuntimeException {
        final String code; final boolean uncertain;
        SqlFailure(String code, boolean uncertain) { super(code, null, false, false); this.code = code; this.uncertain = uncertain; }
    }

    @FunctionalInterface interface Audit { void record(Event event); }
    record Event(String planHandle, String itemHandle, long projectId, long actorId, long commandId,
        Operation operation, String phase, String status, long rowVersion) { }
    enum Outcome { PERSISTED, RELOAD_REQUIRED }
    record Result(Outcome outcome, JdbcNasCopyCleanupCommandReader.Stored command) { }
}
