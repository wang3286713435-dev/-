package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Lease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupItemLedger.ItemLease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.DeletePermit;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Observation;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.State;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Target;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Trusted application orchestration only. No HTTP tuples or caller-supplied observations enter here. */
final class NasCopyCleanupItemExecutor {
    private static final String FAILED = "NAS_COPY_EXECUTION_REJECTED";
    private static final String CONFIG_CHANGED = "NAS_COPY_PROVIDER_CHANGED";
    private static final String IO_TRANSACTION = "NAS_COPY_IO_TRANSACTION_FORBIDDEN";
    private static final String DEADLINE = "NAS_COPY_COMMAND_LEASE_LOST";
    private static final Set<String> SAFE_REASONS = Set.of(FAILED, CONFIG_CHANGED, IO_TRANSACTION, DEADLINE,
        "NAS_COPY_SOURCE_CHANGED", "NAS_COPY_SOURCE_PROOF_UNAVAILABLE", "NAS_COPY_ITEM_LEASE_LOST",
        "NAS_COPY_ITEM_CHANGED", "NAS_COPY_ITEM_REFERENCES_NOT_CLEAR", "NAS_COPY_ITEM_SNAPSHOT_CHANGED",
        "NAS_COPY_PLAN_PAUSED", "NAS_COPY_PLAN_EXPIRED", "NAS_COPY_DELETE_ADMISSION_REJECTED",
        "NAS_COPY_DELETE_PERMIT_INVALID", "NAS_COPY_DELETE_OUTCOME_UNKNOWN", "NAS_COPY_OBJECT_STILL_PRESENT",
        "NAS_COPY_OBSERVATION_INVALID", "NAS_COPY_EXECUTION_CLOSE_FAILED");
    private final DataSource dataSource;
    private final JdbcNasCopyCleanupItemLedger ledger;
    private final NasCopyCleanupObjectPort objects;
    private final ProofFactory proofs;
    private final SqlAdmission admission;
    private final Clock clock;
    private final TransactionTemplate transaction;

    NasCopyCleanupItemExecutor(DataSource dataSource, JdbcNasCopyCleanupItemLedger ledger,
        NasCopyCleanupObjectPort objects, ProofFactory proofs, SqlAdmission admission, Clock clock) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.ledger = Objects.requireNonNull(ledger);
        this.objects = Objects.requireNonNull(objects);
        this.proofs = Objects.requireNonNull(proofs);
        this.admission = Objects.requireNonNull(admission);
        this.clock = Objects.requireNonNull(clock);
        var manager = new DataSourceTransactionManager(dataSource);
        manager.setValidateExistingTransaction(true);
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    Receipt executeReady(Lease command, String itemHandle, long rowVersion, Target target) {
        return execute(command, itemHandle, rowVersion, target, false);
    }

    Receipt recoverIntent(Lease command, String itemHandle, long rowVersion, Target target) {
        return execute(command, itemHandle, rowVersion, target, true);
    }

    private Receipt execute(Lease command, String item, long version, Target target, boolean recovery) {
        outsideSql();
        NasCopyCleanupPolicy.require(command != null && target != null && version >= 1 && item != null
            && item.matches("nci_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"), FAILED);
        VerifiedNasProof proof = null;
        String provider = null;
        var claim = new AtomicReference<ItemLease>();
        var reloadOnly = new AtomicBoolean();
        boolean claimAttempted = false;
        Receipt result = null;
        BusinessException rejection = null;
        try {
            boundary(command);
            provider = providerDigest();
            boundary(command);
            proof = Objects.requireNonNull(proofs.prove(command.plan(), item));
            rehash(command, proof, provider);
            var verified = proof;
            var pinned = provider;
            claimAttempted = true;
            claim.set(sql(command, () -> recovery
                ? ledger.recover(command, item, version, target, pinned, verified)
                : ledger.prepareDelete(command, item, version, target, pinned, verified)));
            result = process(command, item, target, pinned, verified, claim, reloadOnly);
        } catch (RuntimeException failure) {
            String reason = safeReason(failure);
            if (!claimAttempted) rejection = NasCopyCleanupPolicy.rejected(reason);
            else if (reloadOnly.get() || failure instanceof SqlFailure step && step.uncertain)
                result = reload(item, reason);
            else result = recordUnknown(command, item, claim.get(), proof, provider, reason);
        } finally {
            if (proof != null) {
                try { outsideSql(); proof.close(); }
                catch (RuntimeException closeFailure) {
                    // A committed ABSENT or UNKNOWN is not undone. Read back; never issue another write or SDK call.
                    result = reload(item, "NAS_COPY_EXECUTION_CLOSE_FAILED");
                    rejection = null;
                }
            }
        }
        if (rejection != null) throw rejection;
        return result;
    }

    private Receipt process(Lease command, String item, Target target, String provider, VerifiedNasProof proof,
        AtomicReference<ItemLease> claim, AtomicBoolean reloadOnly) {
        Observation before = inspect(command, target, provider);
        rehash(command, proof, provider);
        if (before.state() == State.ABSENT_EXACT)
            return confirm(command, item, claim.get(), proof, provider, before, reloadOnly);

        var permit = new DeletePermit(target, claim.get().expiresAt(), clock, () -> {
            // Both adapter check() and begin() must do this work, with the updated opaque lease.
            rehash(command, proof, provider);
            try {
                claim.set(sql(command, () -> ledger.admitDelete(command, claim.get(), proof, provider, before)));
            } catch (SqlFailure failure) {
                if (failure.uncertain) reloadOnly.set(true); // DeletePermit sanitizes the thrown exception.
                throw failure;
            }
        });
        boundary(command);
        unchanged(provider);
        boundary(command);
        objects.deleteExact(target, permit);
        Observation after = inspect(command, target, provider);
        rehash(command, proof, provider);
        NasCopyCleanupPolicy.require(after.state() == State.ABSENT_EXACT, "NAS_COPY_OBJECT_STILL_PRESENT");
        return confirm(command, item, claim.get(), proof, provider, after, reloadOnly);
    }

    private Receipt confirm(Lease command, String item, ItemLease claim, VerifiedNasProof proof,
        String provider, Observation absent, AtomicBoolean reloadOnly) {
        try {
            sql(command, () -> { ledger.confirmAbsent(command, claim, proof, provider, absent); return null; });
            return new Receipt(item, Outcome.ABSENT_CONFIRMED, "NAS_COPY_ABSENCE_CONFIRMED");
        } catch (RuntimeException failure) {
            // Even a post-write/commit failure must not trigger compensating writes against a possible final receipt.
            reloadOnly.set(true);
            throw failure;
        }
    }

    private Receipt recordUnknown(Lease command, String item, ItemLease claim, VerifiedNasProof proof,
        String provider, String reason) {
        if (claim == null || proof == null || provider == null) return reload(item, reason);
        try {
            rehash(command, proof, provider);
            sql(command, () -> ledger.outcomeUnknown(command, claim, proof, provider));
            return new Receipt(item, Outcome.OUTCOME_UNKNOWN_RECORDED, reason);
        } catch (RuntimeException unavailable) {
            // This says nothing about whether an intent/fence committed. The reader must establish durable state.
            return reload(item, reason);
        }
    }

    private Observation inspect(Lease command, Target target, String provider) {
        boundary(command);
        unchanged(provider);
        boundary(command);
        Observation observation = objects.inspect(target);
        NasCopyCleanupPolicy.require(observation != null && target.equals(observation.target())
            && observation.state() != null && provider.equals(observation.providerDigest()), "NAS_COPY_OBSERVATION_INVALID");
        return observation;
    }

    private void rehash(Lease command, VerifiedNasProof proof, String provider) {
        boundary(command);
        unchanged(provider);
        boundary(command);
        proof.requireCurrentSource();
        boundary(command);
        unchanged(provider);
    }

    private void boundary(Lease command) {
        outsideSql();
        NasCopyCleanupPolicy.require(command.expires() != null && clock.instant().isBefore(command.expires()), DEADLINE);
    }

    private String providerDigest() {
        outsideSql();
        String value = objects.configurationDigest();
        NasCopyCleanupPolicy.require(value != null && value.matches("[0-9a-f]{64}"), CONFIG_CHANGED);
        return value;
    }

    private void unchanged(String provider) {
        NasCopyCleanupPolicy.require(provider.equals(providerDigest()), CONFIG_CHANGED);
    }

    private void outsideSql() {
        NasCopyCleanupPolicy.require(!TransactionSynchronizationManager.isActualTransactionActive()
            && !TransactionSynchronizationManager.isSynchronizationActive()
            && !TransactionSynchronizationManager.hasResource(dataSource), IO_TRANSACTION);
    }

    private <T> T sql(Lease command, Supplier<T> work) {
        outsideSql();
        var returned = new AtomicBoolean();
        try {
            return transaction.execute(status -> {
                admission.require(command);
                T value = work.get();
                returned.set(true);
                return value;
            });
        } catch (RuntimeException failure) {
            throw new SqlFailure(safeReason(failure), returned.get() || failure instanceof TransactionException);
        }
    }

    private static String safeReason(RuntimeException failure) {
        if (failure instanceof SqlFailure step) return step.reason;
        if (failure instanceof BusinessException business && business.getCode() != null
            && SAFE_REASONS.contains(business.getCode()))
            return business.getCode();
        return FAILED;
    }

    private static Receipt reload(String item, String reason) {
        return new Receipt(item, Outcome.RELOAD_REQUIRED, reason);
    }

    private static final class SqlFailure extends RuntimeException {
        private final String reason;
        private final boolean uncertain;
        private SqlFailure(String reason, boolean uncertain) {
            super(reason, null, false, false);
            this.reason = reason;
            this.uncertain = uncertain;
        }
    }

    @FunctionalInterface interface ProofFactory {
        VerifiedNasProof prove(String planHandle, String itemHandle);
    }
    /** SQL-only, same transaction/DS: lock access mutex/project/user before ledger proof/source/key locks.
     * The application resolves the immutable project from command.plan() and checks command.actor().
     * Must not perform NAS/SDK I/O, start an independent transaction, or accept caller verification flags.
     */
    @FunctionalInterface interface SqlAdmission {
        void require(Lease command);
    }
    enum Outcome { ABSENT_CONFIRMED, OUTCOME_UNKNOWN_RECORDED, RELOAD_REQUIRED }
    record Receipt(String itemHandle, Outcome outcome, String reasonCode) { }
}
