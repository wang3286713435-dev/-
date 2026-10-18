package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryCommand;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryResult;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryRequest;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryResult;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionDecision;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.RetryTarget;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Re-enters due retryable jobs through a short canonical-lock transaction.
 *
 * <p>The immutable attempt history is the retry ledger: {@code attempt_no} and
 * {@code finished_at} determine the next retry time. No attempt is created at
 * this boundary. A successful CAS only returns the job to {@code PENDING}, so
 * the existing strict-pending claim path remains the sole attempt creator.</p>
 */
public final class BimLwV2RetryRepository
    implements BimLwV2RetryRequeuePort, BimLwV2ExplicitRetryPort {

    private static final Set<String> ACTIVE_ATTEMPT_STATES = Set.of(
        "QUEUED", "RUNNING", "VALIDATING", "PUBLISHING", "OUTCOME_UNKNOWN"
    );

    private final Ledger ledger;
    private final TransactionRunner transactions;
    private final BimLwV2RetryAdmissionPort admission;
    private final Clock clock;

    public BimLwV2RetryRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        BimLwV2RetryAdmissionPort admission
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
        this.admission = Objects.requireNonNull(admission, "admission");
        this.clock = Clock.systemUTC();
    }

    BimLwV2RetryRepository(
        Ledger ledger,
        TransactionRunner transactions,
        BimLwV2RetryAdmissionPort admission,
        Clock clock
    ) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.admission = Objects.requireNonNull(admission, "admission");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public RetryResult requeueDue(RetryRequest request) {
        RetryRequest safe = Objects.requireNonNull(request, "request");
        Instant now = clock.instant();
        List<Long> candidates = List.copyOf(
            ledger.findDueJobIds(safe, now)
        );
        validateCandidates(candidates, safe.maxJobs());
        int requeued = 0;
        for (long jobId : candidates) {
            if (requeueOne(jobId, safe, now)) requeued++;
        }
        return new RetryResult(candidates.size(), requeued);
    }

    @Override
    public ExplicitRetryResult requeue(ExplicitRetryCommand command) {
        ExplicitRetryCommand safe = Objects.requireNonNull(command, "command");
        Object result = transactions.required(() -> {
            TargetScope unlockedScope = ledger.readTargetScope(safe.jobId());
            ledger.lockCanonicalTarget(unlockedScope);
            JobState job = ledger.lockJob(safe.jobId());
            if (!matches(safe, job)
                || !"RETRYABLE_FAILED".equals(job.status())
                || ledger.newestTargetGeneration(job.scope()) != job.targetGeneration()) {
                return ExplicitRetryResult.NOT_RETRYABLE;
            }
            AdmissionSnapshot assessment = Objects.requireNonNull(
                admission.lockAndEvaluate(retryTarget(job)),
                "BIM-LW explicit retry admission assessment"
            );
            if (assessment.decision() != AdmissionDecision.ADMITTED) {
                return ExplicitRetryResult.NOT_ADMITTED;
            }
            List<AttemptState> attempts = List.copyOf(ledger.lockAttempts(safe.jobId()));
            if (!isExplicitRetryable(safe.jobId(), attempts)) {
                return ExplicitRetryResult.NOT_RETRYABLE;
            }
            return ledger.requeue(job, attempts.getLast())
                ? ExplicitRetryResult.REQUEUED
                : ExplicitRetryResult.NOT_RETRYABLE;
        });
        if (!(result instanceof ExplicitRetryResult retryResult)) {
            throw new IllegalStateException("BIM-LW explicit retry transaction returned no result");
        }
        return retryResult;
    }

    private static boolean matches(ExplicitRetryCommand command, JobState job) {
        TargetScope scope = job.scope();
        return job.jobId() == command.jobId()
            && scope.projectId() == command.projectId()
            && scope.modelId() == command.modelId()
            && scope.fileId() == command.fileId()
            && scope.revisionId() == command.revisionId()
            && scope.sourceRevisionObjectId() == command.sourceRevisionObjectId()
            && scope.sourceObjectVersionId() == command.sourceObjectVersionId()
            && scope.sourceStorageObjectId() == command.sourceStorageObjectId()
            && scope.sourceSizeBytes() == command.sourceSizeBytes()
            && scope.sourceChecksum().equals(command.sourceChecksum());
    }

    private static boolean isExplicitRetryable(
        long jobId,
        List<AttemptState> attempts
    ) {
        if (attempts.isEmpty() || attempts.size() >= BimLwV2RetryRequeuePort.MAX_ATTEMPTS) {
            return false;
        }
        int expectedAttemptNo = 1;
        for (AttemptState attempt : attempts) {
            if (attempt.jobId() != jobId
                || attempt.attemptNo() != expectedAttemptNo++
                || ACTIVE_ATTEMPT_STATES.contains(attempt.status())) {
                return false;
            }
        }
        AttemptState latest = attempts.getLast();
        return "RETRYABLE_FAILED".equals(latest.status())
            && latest.finishedAt() != null;
    }

    private boolean requeueOne(
        long jobId,
        RetryRequest request,
        Instant now
    ) {
        Object result = transactions.required(() -> {
            TargetScope unlockedScope = ledger.readTargetScope(jobId);
            ledger.lockCanonicalTarget(unlockedScope);
            JobState job = ledger.lockJob(jobId);
            if (
                job.jobId() != jobId
                || !unlockedScope.equals(job.scope())
                || !"RETRYABLE_FAILED".equals(job.status())
            ) {
                return Boolean.FALSE;
            }
            if (
                ledger.newestTargetGeneration(job.scope())
                    != job.targetGeneration()
            ) {
                return Boolean.FALSE;
            }
            AdmissionSnapshot assessment = Objects.requireNonNull(
                admission.lockAndEvaluate(retryTarget(job)),
                "BIM-LW retry admission assessment"
            );
            if (assessment.decision() != AdmissionDecision.ADMITTED) {
                return Boolean.FALSE;
            }
            List<AttemptState> attempts = List.copyOf(
                ledger.lockAttempts(jobId)
            );
            if (!isRetryDue(jobId, attempts, request, now)) {
                return Boolean.FALSE;
            }
            return ledger.requeue(job, attempts.getLast());
        });
        if (!(result instanceof Boolean requeued)) {
            throw new IllegalStateException(
                "BIM-LW retry transaction returned no result"
            );
        }
        return requeued;
    }

    private static RetryTarget retryTarget(JobState job) {
        TargetScope scope = job.scope();
        return new RetryTarget(
            job.jobId(),
            job.targetGeneration(),
            scope.projectId(),
            scope.modelId(),
            scope.fileId(),
            scope.revisionId(),
            scope.sourceRevisionObjectId(),
            scope.sourceObjectVersionId(),
            scope.desiredProfile(),
            scope.packageSchemaVersion(),
            scope.desiredWorkerBuildId(),
            scope.desiredConverterVersion(),
            scope.desiredConfigHash()
        );
    }

    private static boolean isRetryDue(
        long jobId,
        List<AttemptState> attempts,
        RetryRequest request,
        Instant now
    ) {
        if (attempts.isEmpty() || attempts.size() >= request.maxAttempts()) {
            return false;
        }
        int expectedAttemptNo = 1;
        for (AttemptState attempt : attempts) {
            if (
                attempt.jobId() != jobId
                || attempt.attemptNo() != expectedAttemptNo++
                || ACTIVE_ATTEMPT_STATES.contains(attempt.status())
            ) {
                return false;
            }
        }
        AttemptState latest = attempts.getLast();
        if (
            !"RETRYABLE_FAILED".equals(latest.status())
            || latest.finishedAt() == null
        ) {
            return false;
        }
        Instant nextRetryAt = latest.finishedAt().plus(
            request.backoffForAttemptCount(attempts.size())
        );
        return !now.isBefore(nextRetryAt);
    }

    private static void validateCandidates(List<Long> candidates, int limit) {
        if (candidates.size() > limit) {
            throw new IllegalStateException(
                "BIM-LW retry finder exceeded its bounded batch"
            );
        }
        Set<Long> unique = new HashSet<>();
        for (Long candidate : candidates) {
            if (candidate == null || candidate <= 0L || !unique.add(candidate)) {
                throw new IllegalStateException(
                    "BIM-LW retry finder returned an invalid job"
                );
            }
        }
    }

    @FunctionalInterface
    interface TransactionRunner {
        Object required(Supplier<?> work);
    }

    interface Ledger {
        List<Long> findDueJobIds(RetryRequest request, Instant now);

        TargetScope readTargetScope(long jobId);

        void lockCanonicalTarget(TargetScope scope);

        JobState lockJob(long jobId);

        long newestTargetGeneration(TargetScope scope);

        List<AttemptState> lockAttempts(long jobId);

        boolean requeue(JobState expectedJob, AttemptState expectedLatestAttempt);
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
        String desiredProfile,
        String packageSchemaVersion,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash
    ) {}

    record JobState(
        long jobId,
        String status,
        long targetGeneration,
        long rowVersion,
        TargetScope scope
    ) {}

    record AttemptState(
        long attemptId,
        long jobId,
        int attemptNo,
        String status,
        Instant finishedAt
    ) {}

    private static final class JdbcLedger implements Ledger {

        private final NamedParameterJdbcTemplate jdbc;
        private final BimLwV2CanonicalSourceFence canonicalSourceFence;

        private JdbcLedger(NamedParameterJdbcTemplate jdbc) {
            this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
            this.canonicalSourceFence = new BimLwV2CanonicalSourceFence(jdbc);
        }

        @Override
        public List<Long> findDueJobIds(
            RetryRequest request,
            Instant now
        ) {
            return jdbc.queryForList("""
                SELECT job.id
                FROM visualization_bim_lw_jobs job
                JOIN visualization_bim_lw_attempts latest
                  ON latest.job_id = job.id
                 AND latest.attempt_no = (
                     SELECT MAX(numbered.attempt_no)
                     FROM visualization_bim_lw_attempts numbered
                     WHERE numbered.job_id = job.id
                 )
                WHERE job.status = 'RETRYABLE_FAILED'
                  AND latest.status = 'RETRYABLE_FAILED'
                  AND latest.finished_at IS NOT NULL
                  AND latest.attempt_no < :maxAttempts
                  AND (
                      SELECT COUNT(*)
                      FROM visualization_bim_lw_attempts counted
                      WHERE counted.job_id = job.id
                  ) < :maxAttempts
                  AND job.target_generation = (
                      SELECT MAX(current_job.target_generation)
                      FROM visualization_bim_lw_jobs current_job
                      WHERE current_job.project_id = job.project_id
                        AND current_job.model_id = job.model_id
                        AND current_job.revision_id = job.revision_id
                        AND current_job.source_object_version_id =
                            job.source_object_version_id
                        AND current_job.desired_profile = job.desired_profile
                  )
                  AND NOT EXISTS (
                      SELECT 1
                      FROM visualization_bim_lw_attempts active_attempt
                      WHERE active_attempt.job_id = job.id
                        AND active_attempt.active_job_id IS NOT NULL
                  )
                  AND TIMESTAMPADD(
                      SECOND,
                      CAST(LEAST(
                          :maxBackoffSeconds,
                          :initialBackoffSeconds * POWER(
                              2,
                              GREATEST(latest.attempt_no - 1, 0)
                          )
                      ) AS SIGNED),
                      latest.finished_at
                  ) <= :now
                ORDER BY latest.finished_at, job.id
                LIMIT :maxJobs
                """, new MapSqlParameterSource()
                .addValue("maxAttempts", request.maxAttempts())
                .addValue(
                    "initialBackoffSeconds",
                    request.initialBackoff().toSeconds()
                )
                .addValue(
                    "maxBackoffSeconds",
                    request.maxBackoff().toSeconds()
                )
                .addValue("now", Timestamp.from(now))
                .addValue("maxJobs", request.maxJobs()), Long.class);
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
                           desired_profile, package_schema_version,
                           desired_worker_build_id,
                           desired_converter_version, desired_config_hash
                    FROM visualization_bim_lw_jobs
                    WHERE id = :jobId
                    """, Map.of("jobId", jobId), (row, rowNumber) ->
                    new TargetScope(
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
                        row.getString("desired_profile"),
                        row.getString("package_schema_version"),
                        row.getString("desired_worker_build_id"),
                        row.getString("desired_converter_version"),
                        row.getString("desired_config_hash")
                    )
                );
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException(
                    "BIM-LW retry job does not exist",
                    error
                );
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
                           desired_profile, package_schema_version,
                           desired_worker_build_id,
                           desired_converter_version, desired_config_hash
                    FROM visualization_bim_lw_jobs
                    WHERE id = :jobId
                    FOR UPDATE
                    """, Map.of("jobId", jobId), (row, rowNumber) ->
                    new JobState(
                        row.getLong("id"),
                        row.getString("status"),
                        row.getLong("target_generation"),
                        row.getLong("row_version"),
                        new TargetScope(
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
                            row.getString("desired_profile"),
                            row.getString("package_schema_version"),
                            row.getString("desired_worker_build_id"),
                            row.getString("desired_converter_version"),
                            row.getString("desired_config_hash")
                        )
                    )
                );
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException(
                    "BIM-LW retry job does not exist",
                    error
                );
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
            if (generation == null || generation < 1L) {
                throw new IllegalStateException(
                    "BIM-LW retry target generation is missing"
                );
            }
            return generation;
        }

        @Override
        public List<AttemptState> lockAttempts(long jobId) {
            return jdbc.query("""
                SELECT id, job_id, attempt_no, status, finished_at
                FROM visualization_bim_lw_attempts
                WHERE job_id = :jobId
                ORDER BY attempt_no
                FOR UPDATE
                """, Map.of("jobId", jobId), (row, rowNumber) -> {
                Timestamp finishedAt = row.getTimestamp("finished_at");
                return new AttemptState(
                    row.getLong("id"),
                    row.getLong("job_id"),
                    row.getInt("attempt_no"),
                    row.getString("status"),
                    finishedAt == null ? null : finishedAt.toInstant()
                );
            });
        }

        @Override
        public boolean requeue(
            JobState expectedJob,
            AttemptState expectedLatestAttempt
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_jobs job
                SET status = 'PENDING',
                    row_version = row_version + 1
                WHERE job.id = :jobId
                  AND job.status = 'RETRYABLE_FAILED'
                  AND job.target_generation = :targetGeneration
                  AND job.row_version = :rowVersion
                  AND EXISTS (
                      SELECT 1
                      FROM visualization_bim_lw_attempts latest
                      WHERE latest.id = :attemptId
                        AND latest.job_id = job.id
                        AND latest.attempt_no = :attemptNo
                        AND latest.status = 'RETRYABLE_FAILED'
                        AND latest.finished_at = :finishedAt
                        AND NOT EXISTS (
                            SELECT 1
                            FROM visualization_bim_lw_attempts newer
                            WHERE newer.job_id = latest.job_id
                              AND newer.attempt_no > latest.attempt_no
                        )
                  )
                  AND NOT EXISTS (
                      SELECT 1
                      FROM visualization_bim_lw_attempts active_attempt
                      WHERE active_attempt.job_id = job.id
                        AND active_attempt.active_job_id IS NOT NULL
                  )
                """, new MapSqlParameterSource()
                .addValue("jobId", expectedJob.jobId())
                .addValue(
                    "targetGeneration",
                    expectedJob.targetGeneration()
                )
                .addValue("rowVersion", expectedJob.rowVersion())
                .addValue("attemptId", expectedLatestAttempt.attemptId())
                .addValue("attemptNo", expectedLatestAttempt.attemptNo())
                .addValue(
                    "finishedAt",
                    Timestamp.from(expectedLatestAttempt.finishedAt())
                )) == 1;
        }

        private static MapSqlParameterSource scopeParameters(
            TargetScope scope
        ) {
            return new MapSqlParameterSource()
                .addValue("projectId", scope.projectId())
                .addValue("modelId", scope.modelId())
                .addValue("fileId", scope.fileId())
                .addValue("revisionId", scope.revisionId())
                .addValue(
                    "sourceRevisionObjectId",
                    scope.sourceRevisionObjectId()
                )
                .addValue(
                    "sourceObjectVersionId",
                    scope.sourceObjectVersionId()
                )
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
