package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.PublicationResult;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryMacAuthority.JobPin;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Internal project route. Viewing status never creates a job, claims a slot, or takes a row lock. */
@Component
public final class BimLwMacManualRoute {
    private final BimLwMacRouteSettings settings;
    private final BimLwV2TemporaryPreviewPolicy policy;
    private final JdbcBimLwMacRouteLedger ledger;
    private final BimLwV2TemporaryMacAuthority authority;
    private final TransactionTemplate writeChecks;
    private final TransactionTemplate readChecks;
    private volatile java.util.function.BooleanSupplier hostAvailable = () -> true;
    private volatile java.util.function.BooleanSupplier hostAdmitted = () -> true;
    private BimLwMacIntakeGate intakeGate = new BimLwMacIntakeGate(null, null);

    @Autowired
    public BimLwMacManualRoute(NamedParameterJdbcTemplate jdbc, PlatformTransactionManager tx,
        BimLwV2TemporaryPreviewPolicy policy, BimLwV2TemporaryPreviewProperties windows, Environment environment) {
        this(jdbc, tx, policy, windows, BimLwMacRouteSettings.from(environment));
        this.hostAvailable = () -> false;
        this.hostAdmitted = () -> false;
        this.intakeGate = new BimLwMacIntakeGate(
            environment.getProperty("delivery.bim-lw.mac-manual-route.submission-open-file"),
            environment.getProperty("delivery.bim-lw.mac-manual-route.submission-open-sha256"));
    }

    BimLwMacManualRoute(NamedParameterJdbcTemplate jdbc, PlatformTransactionManager tx,
        BimLwV2TemporaryPreviewPolicy policy, BimLwV2TemporaryPreviewProperties windows, BimLwMacRouteSettings settings) {
        this(tx, policy, settings, new JdbcBimLwMacRouteLedger(jdbc, settings, windows));
    }

    BimLwMacManualRoute(PlatformTransactionManager tx, BimLwV2TemporaryPreviewPolicy policy,
        BimLwMacRouteSettings settings, JdbcBimLwMacRouteLedger ledger) {
        this.settings = settings;
        this.policy = policy;
        this.ledger = ledger;
        this.authority = new BimLwV2TemporaryMacAuthority(policy, ledger);
        this.writeChecks = new TransactionTemplate(tx);
        this.readChecks = new TransactionTemplate(tx);
        this.readChecks.setReadOnly(true);
    }

    public boolean assignedTo(long projectId) { return ledger.assignedTo(projectId); }
    public boolean ownsJob(long projectId, long jobId) { return ledger.ownsJob(projectId, jobId); }

    public void setLocalHostAvailability(java.util.function.BooleanSupplier hostAvailable) {
        this.hostAvailable = Objects.requireNonNull(hostAvailable);
    }

    public void setLocalHostAdmission(java.util.function.BooleanSupplier hostAdmitted) {
        this.hostAdmitted = Objects.requireNonNull(hostAdmitted);
    }

    public boolean isLocalHostAvailable() {
        return hostAvailable.getAsBoolean();
    }

    public boolean isLocalHostAdmitted() {
        return hostAvailable.getAsBoolean() && hostAdmitted.getAsBoolean();
    }

    /** A revoked requester must not stall later projects in the shared queue. Claim repeats this under lock. */
    public boolean queuedForPickup(long jobId) {
        if (!hostAvailable.getAsBoolean()) return false;
        return Boolean.TRUE.equals(readChecks.execute(status -> ledger.findJob(jobId).map(job -> {
            long projectId = job.source().source().projectId();
            return ledger.audited(projectId, false).isPresent() && ledger.intakeStatus(projectId) == Decision.ALLOWED
                && policy.assessMacCandidateSource(job.requester(), job.source(), job.cohortKey(), false) == Decision.ALLOWED;
        }).orElse(false)));
    }

    /** The write admission runs inside the retry CAS transaction; the file status uses a non-locking projection. */
    public Optional<RetrySelection> retryIdentity(long userId, ExplicitRetryCommand command, boolean locking) {
        if (locking) requireWriteTransaction();
        var selection = new Source(command.projectId(), command.fileId(), command.revisionId(), command.sourceRevisionObjectId(),
            command.sourceObjectVersionId(), command.sourceChecksum(), command.sourceSizeBytes());
        if (userId <= 0) return Optional.empty();
        var job = ledger.retryCandidate(command.jobId(), false).orElse(null);
        if (job == null || job.modelId() != command.modelId()) return Optional.empty();
        var pin = job.source();
        if (!selection.equals(pin.source()) || command.sourceStorageObjectId() != pin.storageObjectId()
            || ledger.physical(selection).filter(pin::equals).isEmpty()) return Optional.empty();
        var decision = assess(userId, selection, locking);
        if (decision.decision() != Decision.ALLOWED) return Optional.empty();
        Target current = decision.target();
        boolean changed = !job.runtime().workerBuildId().equals(current.workerBuildId())
            || !job.runtime().converterVersion().equals(current.converterVersion()) || !job.runtime().configDigest().equals(current.configDigest());
        if (!changed && (current.cohortVersion() != job.routeEpoch() || !job.cohortKey().equals(current.cohortKey()))) return Optional.empty();
        // The original requester remains the audited claimant even when a different authorized employee retries.
        if (job.requester() != userId && policy.assessMacCandidateSource(job.requester(), pin, current.cohortKey(), locking) != Decision.ALLOWED)
            return Optional.empty();
        if (locking && ledger.retryCandidate(command.jobId(), true).filter(job::equals).isEmpty()) return Optional.empty();
        return Optional.of(new RetrySelection(new ExactPendingIdentity(job.jobId(), selection.projectId(), job.modelId(), selection.fileId(),
            selection.revisionId(), selection.revisionObjectId(), selection.objectVersionId(), pin.storageObjectId(),
            pin.physicalVersion(), selection.checksum(), selection.sizeBytes(), job.targetGeneration()), current, changed));
    }

    public Assessment assess(long userId, Source source, boolean forWrite) {
        if (userId <= 0) return Assessment.denied(Decision.FORBIDDEN);
        if (source == null) return Assessment.denied(Decision.SOURCE_CHANGED);
        if (settings.submissionFrozen() || !intakeGate.open()) return Assessment.denied(Decision.PAUSED);
        if (!hostAvailable.getAsBoolean()) return Assessment.denied(Decision.WORKER_UNAVAILABLE);
        var runtime = settings.runtime();
        if (runtime.isEmpty()) return Assessment.denied(Decision.PAUSED);
        return (forWrite ? writeChecks : readChecks).execute(status -> {
            var assignment = ledger.audited(source.projectId(), false);
            if (assignment.isEmpty()) return Assessment.denied(Decision.PAUSED);
            var physical = ledger.physical(source);
            if (physical.isEmpty()) return Assessment.denied(Decision.SOURCE_CHANGED);
            Decision decision = forWrite ? authority.forSubmission(userId, physical.get(), runtime.get())
                : policy.assessMacCandidateSource(userId, physical.get(), settings.cohortKey(), false);
            if (decision != Decision.ALLOWED) return Assessment.denied(decision);
            // After joining the shared cohort lock, fence requests that were waiting when intake closed.
            if (forWrite && !intakeGate.open()) return Assessment.denied(Decision.PAUSED);
            if (!forWrite) {
                Decision availability = ledger.intakeStatus(source.projectId());
                if (availability != Decision.ALLOWED) return Assessment.denied(availability);
            }
            return new Assessment(decision, new Target(runtime.get().workerBuildId(), runtime.get().converterVersion(),
                runtime.get().configDigest(), assignment.get().cohortId(), assignment.get().version(), settings.cohortKey()));
        });
    }

    public Optional<LegacyCandidate> legacyCandidate(long userId, Source source, boolean locking) {
        if (userId <= 0 || source == null || !settings.auditedProjectPool() || settings.submissionFrozen() || !intakeGate.open())
            return Optional.empty();
        if (!hostAvailable.getAsBoolean()) return Optional.empty();
        if (locking) requireWriteTransaction();
        return (locking ? writeChecks : readChecks).execute(status -> {
            var runtime = settings.runtime().orElse(null);
            var assigned = ledger.audited(source.projectId(), false).orElse(null);
            if (runtime == null || assigned == null) return Optional.empty();
            var pin = ledger.physical(source).orElse(null);
            if (pin == null) return Optional.empty();
            var decision = locking ? authority.forSubmission(userId, pin, runtime, true)
                : policy.assessLegacyMacCandidateSource(userId, pin, settings.cohortKey(), false);
            if (decision != Decision.ALLOWED || (locking && !intakeGate.open())
                || (!locking && ledger.intakeStatus(source.projectId()) != Decision.ALLOWED))
                return Optional.empty();
            return Optional.of(new LegacyCandidate(pin.storageObjectId(), pin.physicalVersion(),
                assigned.cohortId(), assigned.version()));
        });
    }

    public record LegacyCandidate(long storageObjectId, String physicalVersion, long cohortId, long cohortVersion) {
        @Override public String toString() { return "LegacyCandidate[<redacted>]"; }
    }

    boolean recordProjectForAdmission(long projectId, Target target, String actor) {
        requireWriteTransaction();
        return ledger.recordProjectForAdmission(projectId, target.cohortId(), actor);
    }

    public Decision forClaim(ExactPendingIdentity expected, BimLwV2AttemptOwnershipProbe slot) {
        requireWriteTransaction();
        return exactJob(expected).map(job -> authority.forClaim(job, slot)).orElse(Decision.SOURCE_CHANGED);
    }

    public Decision inFlight(ExactPendingIdentity expected, BimLwV2AttemptClaim claim, BimLwV2AttemptOwnershipProbe slot) {
        requireWriteTransaction();
        return exactJob(expected).map(job -> authority.inFlight(job, claim, slot)).orElse(Decision.SOURCE_CHANGED);
    }

    public Optional<ReadyVersion> readCommittedReady(ExactPendingIdentity expected, BimLwV2AttemptClaim claim,
        PublicationResult result) {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Temporary Mac READY must be read independently after commit");
        return exactJob(expected).flatMap(job -> authority.readCommittedReady(job, claim, result))
            .map(ready -> new ReadyVersion(ready.projectId(), ready.modelId(), ready.revisionId(), ready.objectVersionId(), ready.pointerEpoch()));
    }

    private Optional<JobPin> exactJob(ExactPendingIdentity expected) {
        if (expected == null) return Optional.empty();
        return ledger.findJob(expected.jobId()).filter(job -> {
            var pin = job.source();
            var source = pin.source();
            return source.projectId()==expected.projectId() && job.modelId()==expected.modelId() && source.fileId()==expected.fileId()
                && source.revisionId()==expected.revisionId() && source.revisionObjectId()==expected.revisionObjectId()
                && source.objectVersionId()==expected.objectVersionId() && source.checksum().equals(expected.sourceChecksum())
                && source.sizeBytes()==expected.sourceSizeBytes() && pin.storageObjectId()==expected.storageObjectId()
                && pin.physicalVersion().equals(expected.physicalObjectVersionId()) && job.targetGeneration()==expected.targetGeneration();
        });
    }

    private static void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new IllegalStateException("Temporary Mac attempt authority must run inside the caller's write transaction");
    }

    public record Target(String workerBuildId, String converterVersion, String configDigest, long cohortId, long cohortVersion,
        String cohortKey) {
        public Target(String workerBuildId, String converterVersion, String configDigest, long cohortId, long cohortVersion) {
            this(workerBuildId, converterVersion, configDigest, cohortId, cohortVersion, null);
        }
    }
    public record Assessment(Decision decision, Target target) {
        public Assessment {
            Objects.requireNonNull(decision);
            if ((decision == Decision.ALLOWED) != (target != null)) throw new IllegalArgumentException("Invalid Mac route assessment");
        }
        private static Assessment denied(Decision decision) { return new Assessment(decision, null); }
    }
    public record RetrySelection(ExactPendingIdentity identity, Target target, boolean targetChanged) { }
    public record ReadyVersion(long projectId, long modelId, long revisionId, long objectVersionId, long pointerEpoch) { }
}
