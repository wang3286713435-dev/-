package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reclaims only an interrupted, already-prepared VISUAL_READY publication.
 *
 * <p>The first transaction deliberately leaves the attempt and job in
 * {@code OUTCOME_UNKNOWN}. External object reconciliation happens only after
 * that state is durable. A second transaction promotes the exact, still-live
 * recovery lease back to {@code PUBLISHING}; only then may the caller invoke
 * the existing READY transaction. Physical object coordinates never cross
 * this repository.</p>
 */
@Repository
public class BimLwV2PublicationRecoveryRepository {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    private final Ledger ledger;
    private final TransactionRunner transactions;

    @Autowired
    public BimLwV2PublicationRecoveryRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager
    ) {
        TransactionTemplate template = new TransactionTemplate(
            transactionManager
        );
        template.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
        template.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.ledger = new JdbcLedger(jdbcTemplate);
        this.transactions = work -> template.execute(status -> work.get());
    }

    BimLwV2PublicationRecoveryRepository(
        Ledger ledger,
        TransactionRunner transactions
    ) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.transactions = Objects.requireNonNull(
            transactions,
            "transactions"
        );
    }

    public RecoveryLease claimOutcomeUnknown(ClaimRecoveryCommand command) {
        ClaimRecoveryCommand safe = validate(command);
        return inTransaction(() -> claimInTransaction(safe));
    }

    public BimLwV2AttemptClaim promoteCompletedBatch(
        PromoteCompletedCommand command
    ) {
        PromoteCompletedCommand safe = Objects.requireNonNull(
            command,
            "command"
        );
        return inTransaction(() -> promoteInTransaction(safe.recoveryLease()));
    }

    private RecoveryLease claimInTransaction(ClaimRecoveryCommand command) {
        LockedCandidate candidate = lockCandidate(
            command.jobId(),
            command.attemptId(),
            null
        );
        JobState job = candidate.job();
        AttemptState attempt = candidate.attempt();
        boolean claimed;
        if (
            "RUNNING".equals(job.status())
                && "PUBLISHING".equals(attempt.status())
        ) {
            if (attempt.leaseValid()) {
                throw new IllegalStateException(
                    "BIM-LW publishing lease is still live"
                );
            }
            claimed = ledger.claimExpiredPublishing(
                job,
                attempt,
                command.leaseOwner(),
                command.fencingToken(),
                command.leaseSeconds()
            );
            if (!claimed) {
                throw new IllegalStateException(
                    "BIM-LW expired publication recovery lost its attempt race"
                );
            }
            if (!ledger.updateJobStatus(job, "RUNNING", "OUTCOME_UNKNOWN")) {
                throw new IllegalStateException(
                    "BIM-LW recovery job transition lost its race"
                );
            }
        } else if (
            "OUTCOME_UNKNOWN".equals(job.status())
                && "OUTCOME_UNKNOWN".equals(attempt.status())
        ) {
            if (attempt.leaseValid()) {
                throw new IllegalStateException(
                    "BIM-LW outcome recovery lease is still live"
                );
            }
            claimed = ledger.reclaimOutcomeUnknown(
                job,
                attempt,
                command.leaseOwner(),
                command.fencingToken(),
                command.leaseSeconds()
            );
            if (!claimed) {
                throw new IllegalStateException(
                    "BIM-LW outcome recovery lost its attempt race"
                );
            }
        } else {
            throw new IllegalStateException(
                "BIM-LW publication is not recoverable from its current state"
            );
        }
        BimLwV2AttemptClaim claim = new BimLwV2AttemptClaim(
            attempt.attemptId(),
            attempt.jobId(),
            Math.addExact(attempt.leaseEpoch(), 1L),
            command.fencingToken()
        );
        return new RecoveryLease(
            claim,
            command.leaseOwner(),
            candidate.artifactSet().artifactSetId(),
            candidate.batch().batchCommand()
        );
    }

    private BimLwV2AttemptClaim promoteInTransaction(
        RecoveryLease recovery
    ) {
        LockedCandidate candidate = lockCandidate(
            recovery.claim().jobId(),
            recovery.claim().attemptId(),
            recovery.batchCommand()
        );
        if (!"OUTCOME_UNKNOWN".equals(candidate.job().status())) {
            throw new IllegalStateException(
                "BIM-LW recovery job is not OUTCOME_UNKNOWN"
            );
        }
        verifyRecoveryLease(candidate.attempt(), recovery);
        if (!sameBatchIdentity(
            candidate.batch().batchCommand(),
            recovery.batchCommand()
        )) {
            throw new IllegalStateException(
                "BIM-LW recovery batch identity changed"
            );
        }
        if (candidate.artifactSet().artifactSetId() != recovery.artifactSetId()) {
            throw new IllegalStateException(
                "BIM-LW recovery artifact identity changed"
            );
        }
        if (!ledger.promoteOutcomeUnknown(
            candidate.job(),
            candidate.attempt()
        )) {
            throw new IllegalStateException(
                "BIM-LW reconciled publication lost its attempt race"
            );
        }
        if (!ledger.updateJobStatus(
            candidate.job(),
            "OUTCOME_UNKNOWN",
            "RUNNING"
        )) {
            throw new IllegalStateException(
                "BIM-LW reconciled publication lost its job race"
            );
        }
        return recovery.claim();
    }

    private LockedCandidate lockCandidate(
        long jobId,
        long attemptId,
        ArtifactStorePort.V2BatchCommand expectedBatch
    ) {
        TargetScope unlocked = ledger.readTargetScope(jobId);
        ledger.lockCanonicalTarget(unlocked);
        JobState job = ledger.lockJob(jobId);
        if (job.jobId() != jobId || !unlocked.equals(job.scope())) {
            throw new IllegalStateException(
                "BIM-LW target scope changed while acquiring recovery lock"
            );
        }
        if (ledger.newestTargetGeneration(job.scope()) != job.targetGeneration()) {
            throw new IllegalStateException(
                "BIM-LW recovery target was superseded"
            );
        }
        AttemptState attempt = ledger.lockAttempt(jobId, attemptId);
        if (attempt.attemptId() != attemptId || attempt.jobId() != jobId) {
            throw new IllegalStateException(
                "BIM-LW recovery attempt identity changed"
            );
        }
        BatchBinding batch = ledger.lockBatch(
            jobId,
            attemptId,
            expectedBatch
        );
        if (
            batch == null
                || batch.jobId() != jobId
                || batch.attemptId() != attemptId
        ) {
            throw new IllegalStateException(
                "BIM-LW recovery batch binding is invalid"
            );
        }
        ArtifactSetState artifact = ledger.lockArtifactSet(jobId, attemptId);
        if (
            artifact == null
                || artifact.jobId() != jobId
                || artifact.attemptId() != attemptId
                || !"VALIDATING".equals(artifact.status())
        ) {
            throw new IllegalStateException(
                "BIM-LW recovery artifact is not the prepared VALIDATING set"
            );
        }
        return new LockedCandidate(job, attempt, batch, artifact);
    }

    private static void verifyRecoveryLease(
        AttemptState attempt,
        RecoveryLease recovery
    ) {
        BimLwV2AttemptClaim claim = recovery.claim();
        boolean exact = "OUTCOME_UNKNOWN".equals(attempt.status())
            && attempt.attemptId() == claim.attemptId()
            && attempt.jobId() == claim.jobId()
            && attempt.leaseEpoch() == claim.leaseEpoch()
            && constantTimeEquals(
                attempt.fencingToken(),
                claim.fencingToken()
            )
            && constantTimeEquals(
                attempt.leaseOwner(),
                recovery.leaseOwner()
            );
        if (!exact) {
            throw new IllegalStateException(
                "BIM-LW recovery fence or owner changed"
            );
        }
        if (!attempt.leaseValid()) {
            throw new IllegalStateException(
                "BIM-LW recovery lease expired before promotion"
            );
        }
    }

    private static boolean sameBatchIdentity(
        ArtifactStorePort.V2BatchCommand left,
        ArtifactStorePort.V2BatchCommand right
    ) {
        return left.batchHandle().equals(right.batchHandle())
            && left.attemptHandle().equals(right.attemptHandle())
            && left.idempotencyKey().equals(right.idempotencyKey());
    }

    private static ClaimRecoveryCommand validate(ClaimRecoveryCommand command) {
        ClaimRecoveryCommand safe = Objects.requireNonNull(command, "command");
        if (safe.jobId() <= 0L || safe.attemptId() <= 0L) {
            throw new IllegalArgumentException(
                "BIM-LW recovery identity is invalid"
            );
        }
        String leaseOwner = requireText(
            safe.leaseOwner(),
            128,
            "leaseOwner"
        );
        if (!isSha256(safe.fencingToken())) {
            throw new IllegalArgumentException(
                "BIM-LW recovery fencing token is invalid"
            );
        }
        if (safe.leaseSeconds() < 1L || safe.leaseSeconds() > 3600L) {
            throw new IllegalArgumentException(
                "BIM-LW recovery lease duration is invalid"
            );
        }
        return new ClaimRecoveryCommand(
            safe.jobId(),
            safe.attemptId(),
            leaseOwner,
            safe.fencingToken(),
            safe.leaseSeconds()
        );
    }

    @SuppressWarnings("unchecked")
    private <T> T inTransaction(Supplier<T> work) {
        Object result = transactions.required(work);
        if (result == null) {
            throw new IllegalStateException(
                "BIM-LW recovery transaction returned no result"
            );
        }
        return (T) result;
    }

    private static String requireText(String value, int maximum, String name) {
        String safe = value == null ? "" : value.trim();
        if (safe.isEmpty() || safe.length() > maximum) {
            throw new IllegalArgumentException("BIM-LW " + name + " is invalid");
        }
        return safe;
    }

    private static boolean isSha256(String value) {
        return value != null && SHA_256.matcher(value).matches();
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) return false;
        return MessageDigest.isEqual(
            left.getBytes(StandardCharsets.UTF_8),
            right.getBytes(StandardCharsets.UTF_8)
        );
    }

    public record ClaimRecoveryCommand(
        long jobId,
        long attemptId,
        String leaseOwner,
        String fencingToken,
        long leaseSeconds
    ) {}

    public record RecoveryLease(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        long artifactSetId,
        ArtifactStorePort.V2BatchCommand batchCommand
    ) {
        public RecoveryLease {
            claim = Objects.requireNonNull(claim, "claim");
            leaseOwner = requireText(leaseOwner, 128, "leaseOwner");
            if (artifactSetId <= 0L) {
                throw new IllegalArgumentException(
                    "artifactSetId must be positive"
                );
            }
            batchCommand = Objects.requireNonNull(
                batchCommand,
                "batchCommand"
            );
        }
    }

    public record PromoteCompletedCommand(RecoveryLease recoveryLease) {
        public PromoteCompletedCommand {
            recoveryLease = Objects.requireNonNull(
                recoveryLease,
                "recoveryLease"
            );
        }
    }

    @FunctionalInterface
    interface TransactionRunner {
        Object required(Supplier<?> work);
    }

    interface Ledger {
        TargetScope readTargetScope(long jobId);

        void lockCanonicalTarget(TargetScope scope);

        JobState lockJob(long jobId);

        long newestTargetGeneration(TargetScope scope);

        AttemptState lockAttempt(long jobId, long attemptId);

        BatchBinding lockBatch(
            long jobId,
            long attemptId,
            ArtifactStorePort.V2BatchCommand expectedBatch
        );

        ArtifactSetState lockArtifactSet(long jobId, long attemptId);

        boolean claimExpiredPublishing(
            JobState expectedJob,
            AttemptState expected,
            String owner,
            String fence,
            long leaseSeconds
        );

        boolean reclaimOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected,
            String owner,
            String fence,
            long leaseSeconds
        );

        boolean updateJobStatus(
            JobState expected,
            String expectedStatus,
            String targetStatus
        );

        boolean promoteOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected
        );
    }

    record TargetScope(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType,
        String desiredProfile
    ) {}

    record JobState(
        long jobId,
        String status,
        long targetGeneration,
        long rowVersion,
        TargetScope scope
    ) {
        JobState withStatus(String targetStatus) {
            return new JobState(
                jobId,
                targetStatus,
                targetGeneration,
                rowVersion,
                scope
            );
        }

        JobState nextVersion() {
            return new JobState(
                jobId,
                status,
                targetGeneration,
                rowVersion + 1L,
                scope
            );
        }
    }

    record AttemptState(
        long attemptId,
        long jobId,
        String status,
        long leaseEpoch,
        String fencingToken,
        String leaseOwner,
        boolean leaseValid
    ) {
        AttemptState withStatus(String targetStatus) {
            return new AttemptState(
                attemptId,
                jobId,
                targetStatus,
                leaseEpoch,
                fencingToken,
                leaseOwner,
                leaseValid
            );
        }

        AttemptState withLeaseOwner(String owner) {
            return new AttemptState(
                attemptId,
                jobId,
                status,
                leaseEpoch,
                fencingToken,
                owner,
                leaseValid
            );
        }

        AttemptState withLeaseValid(boolean valid) {
            return new AttemptState(
                attemptId,
                jobId,
                status,
                leaseEpoch,
                fencingToken,
                leaseOwner,
                valid
            );
        }

        AttemptState withFencingToken(String token) {
            return new AttemptState(
                attemptId,
                jobId,
                status,
                leaseEpoch,
                token,
                leaseOwner,
                leaseValid
            );
        }

        AttemptState claimed(String owner, String fence) {
            return new AttemptState(
                attemptId,
                jobId,
                "OUTCOME_UNKNOWN",
                leaseEpoch + 1L,
                fence,
                owner,
                true
            );
        }
    }

    record BatchBinding(
        long attemptId,
        long jobId,
        String batchHandle,
        String attemptHandle,
        String idempotencyKey
    ) {
        BatchBinding {
            new ArtifactStorePort.V2BatchHandle(batchHandle);
            new ArtifactStorePort.V2AttemptHandle(attemptHandle);
            new ArtifactStorePort.V2IdempotencyKey(idempotencyKey);
        }

        ArtifactStorePort.V2BatchCommand batchCommand() {
            return new ArtifactStorePort.V2BatchCommand(
                new ArtifactStorePort.V2BatchHandle(batchHandle),
                new ArtifactStorePort.V2AttemptHandle(attemptHandle),
                new ArtifactStorePort.V2IdempotencyKey(idempotencyKey)
            );
        }

        BatchBinding withAttemptId(long nextAttemptId) {
            return new BatchBinding(
                nextAttemptId,
                jobId,
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
        }
    }

    record ArtifactSetState(
        long artifactSetId,
        long jobId,
        long attemptId,
        String status
    ) {
        ArtifactSetState withStatus(String targetStatus) {
            return new ArtifactSetState(
                artifactSetId,
                jobId,
                attemptId,
                targetStatus
            );
        }
    }

    private record LockedCandidate(
        JobState job,
        AttemptState attempt,
        BatchBinding batch,
        ArtifactSetState artifactSet
    ) {}

    private static final class JdbcLedger implements Ledger {

        private final NamedParameterJdbcTemplate jdbc;
        private final BimLwV2CanonicalSourceFence canonicalSourceFence;

        private JdbcLedger(NamedParameterJdbcTemplate jdbc) {
            this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
            this.canonicalSourceFence = new BimLwV2CanonicalSourceFence(jdbc);
        }

        @Override
        public TargetScope readTargetScope(long jobId) {
            try {
                return jdbc.queryForObject("""
                    SELECT project_id, model_id, file_id, revision_id,
                           source_revision_object_id, source_object_version_id,
                           source_storage_object_id,
                           source_physical_object_version_id,
                           source_checksum, source_size_bytes, source_mime_type,
                           desired_profile
                    FROM visualization_bim_lw_jobs
                    WHERE id = :jobId
                    """, Map.of("jobId", jobId), (row, rowNumber) -> scope(row));
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException("BIM-LW job does not exist", error);
            }
        }

        @Override
        public void lockCanonicalTarget(TargetScope scope) {
            canonicalSourceFence.lockAndVerify(canonicalTarget(scope));
        }

        @Override
        public JobState lockJob(long jobId) {
            try {
                return jdbc.queryForObject("""
                    SELECT id, status, target_generation, row_version,
                           project_id, model_id, file_id, revision_id,
                           source_revision_object_id, source_object_version_id,
                           source_storage_object_id,
                           source_physical_object_version_id,
                           source_checksum, source_size_bytes, source_mime_type,
                           desired_profile
                    FROM visualization_bim_lw_jobs
                    WHERE id = :jobId
                    FOR UPDATE
                    """, Map.of("jobId", jobId), (row, rowNumber) -> new JobState(
                    row.getLong("id"),
                    row.getString("status"),
                    row.getLong("target_generation"),
                    row.getLong("row_version"),
                    scope(row)
                ));
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException("BIM-LW job does not exist", error);
            }
        }

        @Override
        public long newestTargetGeneration(TargetScope scope) {
            Long generation = jdbc.queryForObject("""
                SELECT MAX(target_generation)
                FROM visualization_bim_lw_jobs
                WHERE project_id = :projectId
                  AND model_id = :modelId
                  AND revision_id = :revisionId
                  AND source_object_version_id = :sourceObjectVersionId
                  AND desired_profile = :desiredProfile
                """, scopeParameters(scope), Long.class);
            if (generation == null || generation <= 0L) {
                throw new IllegalStateException(
                    "BIM-LW recovery target generation is missing"
                );
            }
            return generation;
        }

        @Override
        public AttemptState lockAttempt(long jobId, long attemptId) {
            try {
                return jdbc.queryForObject("""
                    SELECT attempt.id, attempt.job_id, attempt.status,
                           attempt.lease_epoch, attempt.fencing_token,
                           attempt.lease_owner,
                           CASE WHEN attempt.lease_expires_at > NOW()
                               THEN 1 ELSE 0 END AS lease_valid
                    FROM visualization_bim_lw_attempts attempt
                    WHERE attempt.id = :attemptId
                      AND attempt.job_id = :jobId
                    FOR UPDATE
                    """, Map.of(
                    "attemptId", attemptId,
                    "jobId", jobId
                ), (row, rowNumber) -> new AttemptState(
                    row.getLong("id"),
                    row.getLong("job_id"),
                    row.getString("status"),
                    row.getLong("lease_epoch"),
                    row.getString("fencing_token"),
                    row.getString("lease_owner"),
                    row.getInt("lease_valid") == 1
                ));
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException(
                    "BIM-LW recovery attempt does not exist",
                    error
                );
            }
        }

        @Override
        public BatchBinding lockBatch(
            long jobId,
            long attemptId,
            ArtifactStorePort.V2BatchCommand expectedBatch
        ) {
            String exactBatchPredicate = expectedBatch == null
                ? ""
                : """
                  AND batch.batch_handle = :batchHandle
                  AND batch.attempt_handle = :attemptHandle
                  AND batch.idempotency_key = :idempotencyKey
                  """;
            MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("attemptId", attemptId)
                .addValue("jobId", jobId);
            if (expectedBatch != null) {
                parameters
                    .addValue(
                        "batchHandle",
                        expectedBatch.batchHandle().value()
                    )
                    .addValue(
                        "attemptHandle",
                        expectedBatch.attemptHandle().value()
                    )
                    .addValue(
                        "idempotencyKey",
                        expectedBatch.idempotencyKey().value()
                    );
            }
            List<BatchBinding> rows = jdbc.query(("""
                SELECT batch.attempt_id, batch.job_id, batch.batch_handle,
                       batch.attempt_handle, batch.idempotency_key
                FROM visualization_bim_lw_attempt_artifact_batches batch
                WHERE batch.attempt_id = :attemptId
                  AND batch.job_id = :jobId
                """ + exactBatchPredicate + """
                FOR UPDATE
                """), parameters, (row, rowNumber) -> new BatchBinding(
                row.getLong("attempt_id"),
                row.getLong("job_id"),
                row.getString("batch_handle"),
                row.getString("attempt_handle"),
                row.getString("idempotency_key")
            ));
            return rows.size() == 1 ? rows.getFirst() : null;
        }

        @Override
        public ArtifactSetState lockArtifactSet(long jobId, long attemptId) {
            List<ArtifactSetState> rows = jdbc.query("""
                SELECT artifact.id, artifact.job_id, artifact.attempt_id,
                       artifact.status
                FROM visualization_bim_lw_artifact_sets artifact
                WHERE artifact.job_id = :jobId
                  AND artifact.attempt_id = :attemptId
                  AND artifact.status = 'VALIDATING'
                FOR UPDATE
                """, Map.of(
                "attemptId", attemptId,
                "jobId", jobId
            ), (row, rowNumber) -> new ArtifactSetState(
                row.getLong("id"),
                row.getLong("job_id"),
                row.getLong("attempt_id"),
                row.getString("status")
            ));
            return rows.size() == 1 ? rows.getFirst() : null;
        }

        @Override
        public boolean claimExpiredPublishing(
            JobState expectedJob,
            AttemptState expected,
            String owner,
            String fence,
            long leaseSeconds
        ) {
            return claim(
                expectedJob,
                expected,
                owner,
                fence,
                leaseSeconds,
                "PUBLISHING",
                "RUNNING"
            );
        }

        @Override
        public boolean reclaimOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected,
            String owner,
            String fence,
            long leaseSeconds
        ) {
            return claim(
                expectedJob,
                expected,
                owner,
                fence,
                leaseSeconds,
                "OUTCOME_UNKNOWN",
                "OUTCOME_UNKNOWN"
            );
        }

        private boolean claim(
            JobState expectedJob,
            AttemptState expected,
            String owner,
            String fence,
            long leaseSeconds,
            String attemptStatus,
            String jobStatus
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                SET attempt.status = 'OUTCOME_UNKNOWN',
                    attempt.lease_epoch = attempt.lease_epoch + 1,
                    attempt.fencing_token = :newFencingToken,
                    attempt.lease_owner = :newLeaseOwner,
                    attempt.lease_expires_at =
                        DATE_ADD(NOW(), INTERVAL :leaseSeconds SECOND),
                    attempt.finished_at = NULL,
                    attempt.failure_code = 'PUBLICATION_RECONCILING',
                    attempt.failure_message =
                        'Authoritative artifact reconciliation is in progress'
                WHERE attempt.id = :attemptId
                  AND attempt.job_id = :jobId
                  AND attempt.status = :attemptStatus
                  AND attempt.lease_epoch = :leaseEpoch
                  AND attempt.fencing_token = :fencingToken
                  AND (
                    (:attemptStatus = 'PUBLISHING'
                     AND attempt.lease_expires_at IS NOT NULL
                     AND attempt.lease_expires_at <= NOW())
                    OR
                    (:attemptStatus = 'OUTCOME_UNKNOWN'
                     AND ((attempt.lease_owner IS NULL
                           AND attempt.lease_expires_at IS NULL)
                          OR attempt.lease_expires_at <= NOW()))
                  )
                  AND attempt.lease_owner <=> :leaseOwner
                  AND job.status = :jobStatus
                  AND job.target_generation = :targetGeneration
                  AND job.row_version = :jobRowVersion
                """, new MapSqlParameterSource()
                .addValue("attemptId", expected.attemptId())
                .addValue("jobId", expected.jobId())
                .addValue("attemptStatus", attemptStatus)
                .addValue("leaseEpoch", expected.leaseEpoch())
                .addValue("fencingToken", expected.fencingToken())
                .addValue("leaseOwner", expected.leaseOwner())
                .addValue("newFencingToken", fence)
                .addValue("newLeaseOwner", owner)
                .addValue("leaseSeconds", leaseSeconds)
                .addValue("jobStatus", jobStatus)
                .addValue("targetGeneration", expectedJob.targetGeneration())
                .addValue("jobRowVersion", expectedJob.rowVersion())) == 1;
        }

        @Override
        public boolean updateJobStatus(
            JobState expected,
            String expectedStatus,
            String targetStatus
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_jobs
                SET status = :targetStatus, row_version = row_version + 1
                WHERE id = :jobId
                  AND status = :expectedStatus
                  AND target_generation = :targetGeneration
                  AND row_version = :rowVersion
                """, Map.of(
                "jobId", expected.jobId(),
                "expectedStatus", expectedStatus,
                "targetStatus", targetStatus,
                "targetGeneration", expected.targetGeneration(),
                "rowVersion", expected.rowVersion()
            )) == 1;
        }

        @Override
        public boolean promoteOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                SET attempt.status = 'PUBLISHING',
                    attempt.finished_at = NULL,
                    attempt.failure_code = NULL,
                    attempt.failure_message = NULL
                WHERE attempt.id = :attemptId
                  AND attempt.job_id = :jobId
                  AND attempt.status = 'OUTCOME_UNKNOWN'
                  AND attempt.lease_epoch = :leaseEpoch
                  AND attempt.fencing_token = :fencingToken
                  AND attempt.lease_owner = :leaseOwner
                  AND attempt.lease_expires_at > NOW()
                  AND job.status = 'OUTCOME_UNKNOWN'
                  AND job.target_generation = :targetGeneration
                  AND job.row_version = :jobRowVersion
                """, new MapSqlParameterSource()
                .addValue("attemptId", expected.attemptId())
                .addValue("jobId", expected.jobId())
                .addValue("leaseEpoch", expected.leaseEpoch())
                .addValue("fencingToken", expected.fencingToken())
                .addValue("leaseOwner", expected.leaseOwner())
                .addValue("targetGeneration", expectedJob.targetGeneration())
                .addValue("jobRowVersion", expectedJob.rowVersion())) == 1;
        }

        private static TargetScope scope(java.sql.ResultSet row)
            throws java.sql.SQLException {
            return new TargetScope(
                row.getLong("project_id"),
                row.getLong("model_id"),
                row.getLong("file_id"),
                row.getLong("revision_id"),
                row.getLong("source_revision_object_id"),
                row.getLong("source_object_version_id"),
                row.getLong("source_storage_object_id"),
                row.getString("source_physical_object_version_id"),
                row.getString("source_checksum"),
                row.getLong("source_size_bytes"),
                row.getString("source_mime_type"),
                row.getString("desired_profile")
            );
        }

        private static MapSqlParameterSource scopeParameters(
            TargetScope scope
        ) {
            return new MapSqlParameterSource()
                .addValue("projectId", scope.projectId())
                .addValue("modelId", scope.modelId())
                .addValue("fileId", scope.fileId())
                .addValue("revisionId", scope.revisionId())
                .addValue("sourceRevisionObjectId", scope.sourceRevisionObjectId())
                .addValue("sourceObjectVersionId", scope.sourceObjectVersionId())
                .addValue("desiredProfile", scope.desiredProfile());
        }

        private static BimLwV2CanonicalSourceFence.Target canonicalTarget(
            TargetScope scope
        ) {
            return new BimLwV2CanonicalSourceFence.Target(
                scope.projectId(),
                scope.modelId(),
                scope.fileId(),
                scope.revisionId(),
                scope.sourceRevisionObjectId(),
                scope.sourceObjectVersionId(),
                scope.sourceStorageObjectId(),
                scope.sourcePhysicalObjectVersionId(),
                scope.sourceChecksum(),
                scope.sourceSizeBytes(),
                scope.sourceMimeType()
            );
        }
    }
}
