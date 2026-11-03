package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.Created;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.ItemInput;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPreparationReader.Candidate;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPreparationReader.Retained;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.State;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Server-owned creation pipeline. External I/O and descriptor lifetime never cross a SQL transaction. */
final class NasCopyCleanupPlanPreparation {
    private static final String INVALID = "NAS_COPY_PLAN_CREATE_INVALID";
    private static final String UNAVAILABLE = "NAS_COPY_PREPARATION_UNAVAILABLE";
    private static final Set<String> SAFE_CODES = Set.of(INVALID, "NAS_COPY_PLAN_SCOPE_INVALID",
        "NAS_COPY_PLAN_SNAPSHOT_CHANGED", "NAS_COPY_IDEMPOTENCY_CONFLICT", "NAS_COPY_PLAN_WRITE_UNAVAILABLE",
        "NAS_COPY_PREPARATION_READ_UNAVAILABLE", "NAS_COPY_SOURCE_CHANGED", "NAS_COPY_SOURCE_PROOF_UNAVAILABLE",
        "NAS_COPY_CLEANUP_DISABLED", "NAS_COPY_AUTHORIZATION_SCOPE_INVALID", "NAS_COPY_AUTHORIZATION_TRANSACTION_REQUIRED",
        "NAS_COPY_IO_TRANSACTION_FORBIDDEN", "NAS_COPY_PROVIDER_CHANGED", "NAS_COPY_OBSERVATION_INVALID");
    private final DataSource source;
    private final NasCopyCleanupAccess access;
    private final NasCopyCleanupNasProofService proofs;
    private final JdbcNasCopyCleanupPreparationReader preparationReader;
    private final JdbcNasCopyCleanupPlanWriter writer;
    private final JdbcNasCopyCleanupPlanReader reader;
    private final NasCopyCleanupObjectPort objects;
    private final JdbcNasCopyCleanupPlanWriter.Audit audit;
    private final Clock clock;
    private final TransactionTemplate write;

    static NasCopyCleanupPlanPreparation fromSharedJdbc(NamedParameterJdbcTemplate jdbc,
        NasCopyCleanupProperties properties, SystemRoleApplicationService roles, ProjectAccessApplicationService projects,
        AuthorizationMutationLockService locks, NasGenerationContentSafetyVerifier verifier,
        NasCopyCleanupObjectPort port, JdbcNasCopyCleanupPlanWriter.Audit audit, Clock clock) {
        return new NasCopyCleanupPlanPreparation(jdbc, properties, roles, projects, locks, verifier, port, audit, clock);
    }

    private NasCopyCleanupPlanPreparation(NamedParameterJdbcTemplate jdbc, NasCopyCleanupProperties properties,
        SystemRoleApplicationService roles, ProjectAccessApplicationService projects, AuthorizationMutationLockService locks,
        NasGenerationContentSafetyVerifier verifier, NasCopyCleanupObjectPort objects,
        JdbcNasCopyCleanupPlanWriter.Audit audit, Clock clock) {
        Objects.requireNonNull(jdbc);
        this.source = Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource());
        this.clock = Objects.requireNonNull(clock);
        this.objects = Objects.requireNonNull(objects);
        this.audit = Objects.requireNonNull(audit);
        // No injectable preconstructed Access/Proof/Writer can silently carry a different DataSource.
        access = new NasCopyCleanupAccess(source, properties, roles, projects, locks);
        proofs = new NasCopyCleanupNasProofService(jdbc, verifier);
        preparationReader = new JdbcNasCopyCleanupPreparationReader(jdbc);
        writer = new JdbcNasCopyCleanupPlanWriter(jdbc, clock);
        reader = new JdbcNasCopyCleanupPlanReader(jdbc, clock);
        var manager = new DataSourceTransactionManager(source);
        manager.setValidateExistingTransaction(true);
        write = new TransactionTemplate(manager);
        write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    Result prepare(long actor, long project, String idempotencyDigest, Instant cutoff, long maxBytes, List<Long> ids) {
        outsideSql();
        NasCopyCleanupPolicy.require(cutoff != null && cutoff.equals(cutoff.truncatedTo(ChronoUnit.MICROS))
            && !cutoff.isAfter(clock.instant()) && idempotencyDigest != null && idempotencyDigest.matches("[0-9a-f]{64}"), INVALID);
        String request = JdbcNasCopyCleanupPlanWriter.requestDigest(project, actor, cutoff, maxBytes, ids);
        var requested = List.copyOf(ids);
        var opened = new ArrayList<VerifiedNasProof>();
        var inputs = new ArrayList<ItemInput>();
        Created created = null;
        String provider = null;
        RuntimeException failure = null;
        var callbackReturned = new AtomicBoolean();
        boolean writeAttempted = false, unknownCommit = false, closeFailed = false;
        try {
            access.requireRead(project, actor);
            var batch = preparationReader.readOwned(project, requested);
            // readOwned has established the complete set's ownership before this first external boundary.
            provider = providerDigest();
            for (var item : batch.objects()) {
                if (item instanceof Retained retained) {
                    inputs.add(new JdbcNasCopyCleanupPlanWriter.RetainedRef(retained.storageObjectId(), retained.reasonCode()));
                    continue;
                }
                var candidate = (Candidate) item;
                unchanged(provider);
                outsideSql();
                var proof = proofs.prove(project, candidate.fileId(), candidate.sourceBindingId(), candidate.sourceRowVersion(),
                    candidate.target().sizeBytes(), candidate.sourceMtimeMillis(), candidate.target().checksum());
                opened.add(proof);
                rehash(proof, provider);
                unchanged(provider);
                outsideSql();
                Instant inspectionStarted = clock.instant().truncatedTo(ChronoUnit.MICROS);
                var observation = objects.inspect(candidate.target());
                rehash(proof, provider);
                NasCopyCleanupPolicy.require(observation != null && candidate.target().equals(observation.target())
                    && provider.equals(observation.providerDigest()) && observation.state() != null
                    && !observation.observedAt().isAfter(clock.instant())
                    && !observation.observedAt().isBefore(inspectionStarted), "NAS_COPY_OBSERVATION_INVALID");
                if (observation.state() == State.ABSENT_EXACT) {
                    inputs.add(new JdbcNasCopyCleanupPlanWriter.RetainedRef(candidate.storageObjectId(), "NAS_COPY_TARGET_CHANGED"));
                } else {
                    inputs.add(new JdbcNasCopyCleanupPlanWriter.Snapshot(candidate.fileId(), candidate.sourceBindingId(),
                        candidate.sourceRowVersion(), candidate.sourceMtimeMillis(), candidate.sourceUriDigest(), candidate.sourcePathDigest(),
                        proof.observedAt(), candidate.target(), candidate.objectCreatedAt(), candidate.objectUpdatedAt(), provider,
                        NasCopyCleanupPolicy.ItemState.READY, null, proof));
                }
            }
            for (var proof : opened) rehash(proof, provider);
            unchanged(provider);
            var prepared = new JdbcNasCopyCleanupPlanWriter.Request(project, actor, idempotencyDigest, request, cutoff, maxBytes, inputs);
            writeAttempted = true;
            outsideSql();
            created = write.execute(status -> {
                access.requireWrite(project, actor); // Authorization mutex/project/user precede all Writer locks.
                var receipt = writer.create(prepared, audit);
                access.requireWrite(project, actor);
                callbackReturned.set(true);
                return receipt;
            });
        } catch (RuntimeException rejected) {
            failure = rejected;
            unknownCommit = writeAttempted && (callbackReturned.get() || rejected instanceof TransactionException);
        } finally {
            for (var proof : opened) {
                try { outsideSql(); proof.close(); }
                catch (RuntimeException closeFailure) { closeFailed = true; } // Still close every remaining descriptor.
            }
        }
        if (unknownCommit || closeFailed) return reload(created);
        if (failure != null) throw sanitized(failure);
        if (created == null) return reload(null);
        try {
            unchanged(provider);
            access.requireRead(project, actor);
            var summary = reader.summary(project, created.planHandle());
            unchanged(provider);
            return new Result(created.planHandle(), Outcome.READ_BACK_CONFIRMED, summary);
        } catch (RuntimeException postCommitFailure) {
            return reload(created); // Committed plan may exist; no SDK, compensation, or automatic recreation.
        }
    }

    private void rehash(VerifiedNasProof proof, String provider) {
        unchanged(provider);
        outsideSql();
        proof.requireCurrentSource();
        unchanged(provider);
    }
    private String providerDigest() {
        outsideSql();
        String digest = objects.configurationDigest();
        NasCopyCleanupPolicy.require(digest != null && digest.matches("[0-9a-f]{64}"), "NAS_COPY_PROVIDER_CHANGED");
        return digest;
    }
    private void unchanged(String provider) { NasCopyCleanupPolicy.require(provider.equals(providerDigest()), "NAS_COPY_PROVIDER_CHANGED"); }
    private void outsideSql() {
        NasCopyCleanupPolicy.require(!TransactionSynchronizationManager.isActualTransactionActive()
            && !TransactionSynchronizationManager.isSynchronizationActive() && TransactionSynchronizationManager.getResourceMap().isEmpty(),
            "NAS_COPY_IO_TRANSACTION_FORBIDDEN");
    }
    private static BusinessException sanitized(RuntimeException failure) {
        return NasCopyCleanupPolicy.rejected(failure instanceof BusinessException business && business.getCode() != null
            && SAFE_CODES.contains(business.getCode()) ? business.getCode() : UNAVAILABLE);
    }
    private static Result reload(Created created) {
        return new Result(created == null ? null : created.planHandle(), Outcome.RELOAD_REQUIRED, null);
    }
    enum Outcome { READ_BACK_CONFIRMED, RELOAD_REQUIRED }
    record Result(String planHandle, Outcome outcome, JdbcNasCopyCleanupPlanReader.Summary summary) { }
}
