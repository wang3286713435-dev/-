package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED;
import static com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN;
import static com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.PAUSED;
import static com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.SOURCE_CHANGED;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.PublicationResult;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Transactional authorization for a manually selected temporary-project IFC on the Mac route. */
final class BimLwV2TemporaryMacAuthority {
    private final BimLwV2TemporaryPreviewPolicy temporary;
    private final Ledger ledger;

    BimLwV2TemporaryMacAuthority(BimLwV2TemporaryPreviewPolicy temporary, Ledger ledger) {
        this.temporary = Objects.requireNonNull(temporary);
        this.ledger = Objects.requireNonNull(ledger);
    }

    Decision forSubmission(long requester, SourcePin expected, RuntimePin runtime) {
        return forSubmission(requester, expected, runtime, false);
    }

    Decision forSubmission(long requester, SourcePin expected, RuntimePin runtime, boolean legacy) {
        requireWriteTransaction();
        var grant = activeRoute(expected).orElse(null);
        if (grant == null || !grant.intakeEnabled()) return PAUSED;
        if (requester <= 0) return FORBIDDEN;
        if (!expected.equals(grant.source()) || !runtime.equals(grant.runtime())) return SOURCE_CHANGED;
        // Submission is independent of the local execution slot being busy.
        return legacy ? temporary.assessLegacyMacCandidateSource(requester, grant.source(), grant.cohortKey(), true)
            : temporary.assessMacCandidateSource(requester, grant.source(), grant.cohortKey());
    }

    Decision forClaim(JobPin expected, BimLwV2AttemptOwnershipProbe slot) {
        requireWriteTransaction();
        Decision common = authorizeJob(expected, true);
        if (common != ALLOWED) return common;
        var job = ledger.lockJob(expected.jobId()).orElse(null);
        if (job == null || !job.matches(expected) || job.state() != JobState.PENDING) return SOURCE_CHANGED;
        slot.assertOwned();
        return ALLOWED;
    }

    Decision inFlight(JobPin expected, BimLwV2AttemptClaim claim, BimLwV2AttemptOwnershipProbe slot) {
        requireWriteTransaction();
        if (!validClaim(expected, claim)) return FORBIDDEN;
        Decision common = authorizeJob(expected, false);
        if (common != ALLOWED) return common;
        var job = ledger.lockJob(expected.jobId()).orElse(null);
        if (job == null || !job.matches(expected) || job.state() != JobState.RUNNING) return SOURCE_CHANGED;
        var binding = ledger.lockLiveLocalAttempt(claim.attemptId()).orElse(null);
        if (binding == null || !binding.job().equals(expected) || !binding.matches(claim)) return FORBIDDEN;
        slot.assertOwned();
        return ALLOWED;
    }

    /** No receipt is produced by a container result, a pending transaction, or a superseded pointer. */
    Optional<ReadyVersion> readCommittedReady(JobPin expected, BimLwV2AttemptClaim claim, PublicationResult result) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Mac READY must be independently observed after commit");
        }
        if (!validClaim(expected, claim) || result == null || result.pointerId() <= 0
            || result.currentArtifactSetId() <= 0 || result.pointerEpoch() <= 0) return Optional.empty();
        return ledger.readCommittedReady(expected, result.pointerId())
            .filter(ready -> ready.job().equals(expected) && ready.attemptId() == claim.attemptId()
                && ready.leaseEpoch() == claim.leaseEpoch() && digest(claim.fencingToken()).equals(ready.fencingDigest())
                && ready.pointerId() == result.pointerId()
                && ready.artifactSetId() == result.currentArtifactSetId() && ready.pointerEpoch() == result.pointerEpoch())
            .map(ready -> new ReadyVersion(expected.source().source().projectId(), expected.modelId(),
                expected.source().source().revisionId(), expected.source().source().objectVersionId(), ready.pointerEpoch()));
    }

    private Decision authorizeJob(JobPin job, boolean newClaim) {
        var grant = activeRoute(job.source()).orElse(null);
        if (grant == null || (newClaim && !grant.intakeEnabled())) return PAUSED;
        if (job.routeEpoch() != grant.routeEpoch() || !job.source().equals(grant.source())
            || !job.runtime().equals(grant.runtime()) || !job.cohortKey().equals(grant.cohortKey())) return SOURCE_CHANGED;
        return temporary.assessMacCandidateSource(job.requester(), grant.source(), grant.cohortKey());
    }

    private Optional<RouteGrant> activeRoute(SourcePin selected) {
        return ledger.lockAuditedMacRoute(selected).filter(route -> route.source().source().projectId() == selected.source().projectId()
            && route.switchAuditId() > 0 && route.routeEpoch() > 0 && route.concurrency() == 1
            && route.remoteDrained() && route.executionEnabled());
    }

    private static void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("Temporary Mac authorization requires the caller's write transaction");
        }
    }

    private static boolean validClaim(JobPin job, BimLwV2AttemptClaim claim) {
        return claim != null && claim.jobId() == job.jobId() && claim.attemptId() > 0 && claim.leaseEpoch() > 0
            && claim.fencingToken() != null && !claim.fencingToken().isBlank();
    }

    interface Ledger {
        Optional<RouteGrant> lockAuditedMacRoute(SourcePin selected);

        /** Approved MANUAL_HIGH/MANUAL job, exact cohort, current target generation; lock after source. */
        Optional<JobRow> lockJob(long jobId);

        /** Read under lock: Mac binding (not a remote binding), current epoch and live DB lease. */
        Optional<LocalBinding> lockLiveLocalAttempt(long attemptId);

        /** Independent committed read: current source and READY pointer, verified set, READY job and SUCCEEDED attempt. */
        Optional<CommittedReady> readCommittedReady(JobPin expected, long pointerId);
    }

    record SourcePin(Source source, long storageObjectId, String physicalVersion) {
        SourcePin {
            Objects.requireNonNull(source);
            if (source.projectId() <= 0 || source.fileId() <= 0 || source.revisionId() <= 0 || source.revisionObjectId() <= 0
                || source.objectVersionId() <= 0 || source.sizeBytes() <= 0 || source.checksum() == null
                || !source.checksum().matches("[0-9a-f]{64}") || storageObjectId <= 0
                || physicalVersion == null || physicalVersion.isBlank()) {
                throw new IllegalArgumentException("Incomplete temporary Mac source pin");
            }
        }

        @Override public String toString() { return "SourcePin[private]"; }
    }

    record RuntimePin(String workerBuildId, String converterVersion, String configDigest) {
        RuntimePin {
            if (workerBuildId == null || !workerBuildId.matches("sha256:[0-9a-f]{64}")
                || converterVersion == null || converterVersion.isBlank() || converterVersion.length() > 128
                || converterVersion.chars().anyMatch(Character::isISOControl)
                || configDigest == null || !configDigest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Incomplete temporary Mac runtime pin");
            }
        }
    }

    record RouteGrant(SourcePin source, RuntimePin runtime, String cohortKey, long routeEpoch, long switchAuditId,
        int concurrency, boolean remoteDrained, boolean intakeEnabled, boolean executionEnabled) {
        RouteGrant {
            Objects.requireNonNull(source);
            Objects.requireNonNull(runtime);
            if (cohortKey == null || !cohortKey.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Temporary Mac requires an exact rollout key");
            }
        }
    }

    record JobPin(long jobId, long modelId, long requester, SourcePin source, RuntimePin runtime, long routeEpoch,
        long targetGeneration, String cohortKey) {
        JobPin {
            Objects.requireNonNull(source);
            Objects.requireNonNull(runtime);
            if (jobId <= 0 || modelId <= 0 || requester <= 0 || routeEpoch <= 0 || targetGeneration <= 0
                || cohortKey == null || !cohortKey.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Incomplete temporary Mac job pin");
            }
        }
    }

    enum JobState { PENDING, RUNNING }
    record JobRow(JobPin job, JobState state) {
        boolean matches(JobPin expected) { return expected.equals(job); }
    }

    record LocalBinding(JobPin job, long attemptId, long leaseEpoch, String fencingDigest) {
        boolean matches(BimLwV2AttemptClaim claim) {
            return attemptId == claim.attemptId() && leaseEpoch == claim.leaseEpoch()
                && digest(claim.fencingToken()).equals(fencingDigest);
        }

        @Override public String toString() { return "LocalBinding[private]"; }
    }

    record CommittedReady(JobPin job, long attemptId, long leaseEpoch, String fencingDigest, long pointerId,
        long pointerEpoch, long artifactSetId) {
        @Override public String toString() { return "CommittedReady[private]"; }
    }

    record ReadyVersion(long projectId, long modelId, long revisionId, long objectVersionId, long pointerEpoch) { }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
