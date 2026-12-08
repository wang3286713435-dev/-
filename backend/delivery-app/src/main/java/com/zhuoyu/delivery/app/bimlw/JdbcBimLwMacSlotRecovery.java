package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Reconciles a persisted claim intent while the caller owns the exclusive host slot. */
final class JdbcBimLwMacSlotRecovery implements BimLwMacProjectSlots.Recovery {
    private static final Set<String> NEVER_STARTED = Set.of("PENDING", "CANCELED", "SUPERSEDED");
    private static final Map<String,String> TERMINAL_ATTEMPT = Map.of(
        "READY", "SUCCEEDED", "FINAL_FAILED", "FINAL_FAILED", "RETRYABLE_FAILED", "RETRYABLE_FAILED",
        "CANCELED", "CANCELED", "SUPERSEDED", "SUPERSEDED");

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final BimLwMacSingleClaimCoordinator.TerminalCleanup cleanup;
    private final Path attemptsRoot;

    JdbcBimLwMacSlotRecovery(NamedParameterJdbcTemplate jdbc, PlatformTransactionManager manager,
                             Path attemptsRoot, BimLwMacSingleClaimCoordinator.TerminalCleanup cleanup) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.cleanup = Objects.requireNonNull(cleanup);
        this.attemptsRoot = Objects.requireNonNull(attemptsRoot);
        if (!attemptsRoot.isAbsolute() || !attemptsRoot.normalize().equals(attemptsRoot)) {
            throw new IllegalArgumentException("An absolute, normalized attempts root is required");
        }
        transactions = new TransactionTemplate(Objects.requireNonNull(manager));
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setTimeout(3);
    }

    @Override
    public boolean isSafeToRelease(BimLwMacProjectSlots.Pending pending, BimLwV2AttemptOwnershipProbe guard) {
        Objects.requireNonNull(guard).assertOwned();
        if (pending == null || pending.projectId() <= 0 || pending.jobId() <= 0
            || pending.selectionHash() == null || !pending.selectionHash().matches("[0-9a-f]{64}")
            || pending.fenceHash() == null || !pending.fenceHash().matches("[0-9a-f]{64}")
            || TransactionSynchronizationManager.isActualTransactionActive()) return false;

        Snapshot observed = snapshot(pending);
        guard.assertOwned();
        if (observed == null) return false;
        if (observed.claim() == null) return true;

        BimLwV2AttemptClaim claim = observed.claim();
        Path root = attemptsRoot.resolve("attempt-" + claim.jobId() + "-" + claim.attemptId());
        try {
            // The injected implementation must prove the scoped host, container and scratch cleanup.
            cleanup.requireTerminalAndClean(claim, root, guard);
        } catch (RuntimeException unconfirmed) {
            guard.assertOwned();
            return false;
        }
        guard.assertOwned();
        Snapshot confirmed = snapshot(pending);
        guard.assertOwned();
        return observed.equals(confirmed);
    }

    private Snapshot snapshot(BimLwMacProjectSlots.Pending pending) {
        try {
            return transactions.execute(ignored -> lockedSnapshot(pending));
        } catch (DataAccessException | TransactionException | IllegalArgumentException uncertain) {
            // A lock conflict, failed commit, incomplete identity or unavailable DB cannot release a host slot.
            return null;
        }
    }

    private Snapshot lockedSnapshot(BimLwMacProjectSlots.Pending pending) {
        var params = Map.of("project", pending.projectId(), "job", pending.jobId(), "fence", pending.fenceHash(),
            "schema", BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION);
        // The claim path takes the job lock before it inserts an attempt. Never acquire canonical-source
        // locks here: recovery needs the persisted job identity even when the file has since changed.
        var jobs = jdbc.query("""
            SELECT id, project_id, model_id, file_id, revision_id, source_revision_object_id,
                   source_object_version_id, source_storage_object_id, source_physical_object_version_id,
                   source_checksum, source_size_bytes, target_generation, status, row_version
            FROM visualization_bim_lw_jobs
            WHERE id=:job AND project_id=:project AND desired_profile='BIM_VIEW'
              AND package_schema_version=:schema AND LOWER(source_mime_type)='application/ifc'
            FOR UPDATE NOWAIT
            """, params, (row,i) -> new Job(new ExactPendingIdentity(row.getLong("id"), row.getLong("project_id"),
                row.getLong("model_id"), row.getLong("file_id"), row.getLong("revision_id"),
                row.getLong("source_revision_object_id"), row.getLong("source_object_version_id"),
                row.getLong("source_storage_object_id"), row.getString("source_physical_object_version_id"),
                row.getString("source_checksum"), row.getLong("source_size_bytes"), row.getLong("target_generation")),
                row.getString("status"), row.getLong("row_version")));
        if (jobs.size() != 1) return null;
        Job job = jobs.get(0);
        if (job.status() == null || !pending.selectionHash().equals(BimLwMacProjectSlots.selectionHash(job.identity()))) return null;

        if (!jdbc.queryForList("""
            SELECT id FROM visualization_bim_lw_attempts
            WHERE active_job_id=:job LIMIT 1 FOR UPDATE NOWAIT
            """, params, Long.class).isEmpty()) return null;

        var latest = jdbc.query("""
            SELECT id, lease_epoch, status, finished_at IS NOT NULL AS finished,
                   (lease_owner IS NULL AND lease_expires_at IS NULL) AS lease_released,
                   CASE WHEN SHA2(CONVERT(fencing_token USING utf8mb4),256)=:fence
                        THEN fencing_token END AS matched_token
            FROM visualization_bim_lw_attempts WHERE job_id=:job ORDER BY attempt_no DESC
            LIMIT 1 FOR UPDATE NOWAIT
            """, params, (row,i) -> new Attempt(row.getLong("id"), row.getLong("lease_epoch"), row.getString("status"),
                row.getBoolean("finished"), row.getBoolean("lease_released"), row.getString("matched_token")));
        // Recovery can rotate a fence on the same attempt. An unmatched history is never proof of no claim.
        if (latest.isEmpty()) return NEVER_STARTED.contains(job.status()) ? new Snapshot(job, null) : null;
        Attempt attempt = latest.get(0);
        // Superseding a job leaves an already finished attempt in its original terminal state.
        boolean terminal = attempt.status() != null && ("SUPERSEDED".equals(job.status())
            ? TERMINAL_ATTEMPT.containsValue(attempt.status()) : attempt.status().equals(TERMINAL_ATTEMPT.get(job.status())));
        if (!terminal || attempt.token() == null || !attempt.token().matches("[0-9a-f]{64}") || attempt.id() <= 0 || attempt.epoch() <= 0
            || !attempt.finished() || !attempt.leaseReleased()) {
            return null;
        }
        return new Snapshot(job, new BimLwV2AttemptClaim(attempt.id(), pending.jobId(), attempt.epoch(), attempt.token()));
    }

    private record Job(ExactPendingIdentity identity, String status, long rowVersion) { }
    private record Snapshot(Job job, BimLwV2AttemptClaim claim) { }
    private record Attempt(long id, long epoch, String status, boolean finished, boolean leaseReleased, String token) {
        @Override public String toString() { return "MacAttempt[id=" + id + ", status=" + status + "]"; }
    }
}
