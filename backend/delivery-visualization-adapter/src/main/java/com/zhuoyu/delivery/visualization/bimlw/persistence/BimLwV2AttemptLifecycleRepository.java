package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExpiredAttemptRecoveryPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecyclePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
 * Owns short, fenced lifecycle transitions for one BIM-LW V2 attempt.
 *
 * <p>Every write re-locks the canonical source binding, the current desired
 * target generation, and the exact attempt. No physical storage address is
 * accepted or persisted by this boundary.</p>
 */
@Repository
public class BimLwV2AttemptLifecycleRepository
    implements BimLwV2ExpiredAttemptRecoveryPort {

    private static final Set<String> OWNED_STATES = Set.of(
        "RUNNING", "VALIDATING", "PUBLISHING"
    );
    private static final Set<String> RECOVERABLE_EXPIRED_STATES = Set.of(
        "RUNNING", "VALIDATING"
    );
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern FAILURE_CODE = Pattern.compile("[A-Z0-9_]{1,96}");

    private final Ledger ledger;
    private final TransactionRunner transactions;
    private final NamedParameterJdbcTemplate jdbc;
    private final BimLwV2TemporaryMetadataTransactions temporaryTransactions;
    private BimLwV2TemporaryPreviewPolicy temporaryPreview;
    private BimLwMacManualRoute macManualRoute;

    @Autowired(required = false)
    void setMacManualRoute(BimLwMacManualRoute route) { macManualRoute = Objects.requireNonNull(route); }

    @Autowired
    public void setTemporaryPreview(BimLwV2TemporaryPreviewPolicy policy) { temporaryPreview = Objects.requireNonNull(policy); }

    @Autowired
    public BimLwV2AttemptLifecycleRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbc = jdbcTemplate;
        this.temporaryTransactions = new BimLwV2TemporaryMetadataTransactions(jdbcTemplate, transactionManager);
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
        template.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.ledger = new JdbcLedger(jdbcTemplate);
        this.transactions = work -> template.execute(status -> work.get());
    }

    BimLwV2AttemptLifecycleRepository(
        Ledger ledger,
        TransactionRunner transactions
    ) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.jdbc = null;
        this.temporaryTransactions = null;
    }

    public void renewLease(RenewLeaseCommand command) {
        renewLease(command, null);
    }

    private void renewLease(RenewLeaseCommand command, MacAttempt mac) {
        RenewLeaseCommand safe = Objects.requireNonNull(command, "command");
        validateClaim(safe.claim());
        String leaseOwner = requiredText(safe.leaseOwner(), 128, "leaseOwner");
        if (safe.leaseSeconds() < 1L || safe.leaseSeconds() > 3600L) {
            throw new IllegalArgumentException("BIM-LW lease duration is invalid");
        }
        inTransaction(safe.claim(), () -> {
            LockedLifecycle lifecycle = lockCurrentLifecycle(safe.claim());
            verifyOwnedAttempt(lifecycle.attempt(), safe.claim(), leaseOwner, true);
            requireMacAuthority(mac, safe.claim());
            if (!ledger.renewLease(
                lifecycle.job(),
                lifecycle.attempt(),
                leaseOwner,
                safe.leaseSeconds()
            )) {
                throw new IllegalStateException(
                    "BIM-LW attempt lease renewal lost its ownership race"
                );
            }
            return Boolean.TRUE;
        }, true, mac);
    }

    public void failOwnedAttempt(FailOwnedAttemptCommand command) {
        failOwnedAttempt(command, null);
    }

    private void failOwnedAttempt(FailOwnedAttemptCommand command, MacAttempt mac) {
        FailOwnedAttemptCommand safe = Objects.requireNonNull(command, "command");
        validateClaim(safe.claim());
        String leaseOwner = requiredText(safe.leaseOwner(), 128, "leaseOwner");
        AttemptFailureDisposition disposition = Objects.requireNonNull(
            safe.disposition(),
            "disposition"
        );
        String targetStatus = disposition == AttemptFailureDisposition.RETRYABLE
            ? "RETRYABLE_FAILED"
            : "FINAL_FAILED";
        String failureCode = normalizedFailureCode(safe.failureCode());
        validateFailureMessage(safe.failureMessage());
        String failureMessage = "BIM-LW processing failed (" + failureCode + ")";

        inTransaction(safe.claim(), () -> {
            LockedLifecycle lifecycle = lockCurrentLifecycle(safe.claim());
            verifyOwnedAttempt(lifecycle.attempt(), safe.claim(), leaseOwner, true);
            requireMacAuthority(mac, safe.claim());
            if (!ledger.failAttempt(
                lifecycle.job(),
                lifecycle.attempt(),
                targetStatus,
                failureCode,
                failureMessage
            )) {
                throw new IllegalStateException(
                    "BIM-LW owned attempt failure transition lost its race"
                );
            }
            if (!ledger.updateJobStatus(lifecycle.job(), targetStatus)) {
                throw new IllegalStateException(
                    "BIM-LW job failure transition lost its race"
                );
            }
            return Boolean.TRUE;
        }, true, mac);
    }

    /**
     * Fences expired RUNNING/VALIDATING attempts before new work is claimed.
     *
     * <p>Each candidate is recovered in its own short transaction. The
     * canonical source, job, and attempt are locked in that order; the old
     * lease epoch is incremented before the job becomes pending again, so a
     * late worker can no longer renew, fail, or publish with its former claim.
     * PUBLISHING is deliberately excluded because its 8+1 artifact outcome
     * must be authoritatively reconciled instead of blindly requeued.</p>
     */
    @Override
    public int recoverExpiredAttempts(int maxAttempts) {
        if (maxAttempts < 1 || maxAttempts > 100) {
            throw new IllegalArgumentException(
                "BIM-LW expired-attempt recovery limit is invalid"
            );
        }
        int recovered = 0;
        for (ExpiredAttemptCandidate candidate
            : ledger.findExpiredActiveAttempts(maxAttempts)) {
            if (recoverExpiredAttempt(candidate)) recovered++;
        }
        return recovered;
    }

    private boolean recoverExpiredAttempt(ExpiredAttemptCandidate candidate) {
        Object result = transactions.required(() -> {
            TargetScope unlockedScope = ledger.readTargetScope(candidate.jobId());
            ledger.lockCanonicalTarget(unlockedScope);
            JobState job = ledger.lockJob(candidate.jobId());
            if (!"RUNNING".equals(job.status())) return Boolean.FALSE;
            if (job.jobId() != candidate.jobId()
                || !unlockedScope.equals(job.scope())) {
                throw new IllegalStateException(
                    "BIM-LW target scope changed while recovering its expired attempt"
                );
            }
            if (ledger.newestTargetGeneration(job.scope())
                != job.targetGeneration()) {
                return Boolean.FALSE;
            }
            AttemptState attempt = ledger.lockAttempt(
                candidate.jobId(),
                candidate.attemptId()
            );
            if (!candidate.matches(attempt)
                || !RECOVERABLE_EXPIRED_STATES.contains(attempt.status())
                || attempt.leaseValid()) {
                return Boolean.FALSE;
            }
            if (!ledger.recoverExpiredAttempt(job, attempt)) {
                return Boolean.FALSE;
            }
            if (!ledger.updateJobStatus(job, "PENDING")) {
                throw new IllegalStateException(
                    "BIM-LW expired-attempt job recovery lost its race"
                );
            }
            return Boolean.TRUE;
        });
        if (!(result instanceof Boolean recovered)) {
            throw new IllegalStateException(
                "BIM-LW expired-attempt recovery transaction returned no result"
            );
        }
        return recovered;
    }

    public void markOutcomeUnknown(MarkOutcomeUnknownCommand command) {
        markOutcomeUnknown(command, false, null);
    }

    public void markRemoteOutcomeUnknown(MarkOutcomeUnknownCommand command) {
        markOutcomeUnknown(command, true, null);
    }

    private void markOutcomeUnknown(MarkOutcomeUnknownCommand command, boolean remoteMetadataCaller, MacAttempt mac) {
        MarkOutcomeUnknownCommand safe = Objects.requireNonNull(command, "command");
        validateClaim(safe.claim());
        Supplier<Boolean> work = () -> {
            LockedLifecycle lifecycle = lockCurrentLifecycle(safe.claim());
            AttemptState attempt = lifecycle.attempt();
            verifyExactFence(attempt, safe.claim());
            requireMacAuthority(mac, safe.claim());
            if (!"PUBLISHING".equals(attempt.status())) {
                throw new IllegalStateException(
                    "BIM-LW attempt must be PUBLISHING before outcome becomes unknown"
                );
            }
            if (!ledger.markAttemptOutcomeUnknown(lifecycle.job(), attempt)) {
                throw new IllegalStateException(
                    "BIM-LW attempt outcome transition lost its fence race"
                );
            }
            if (!ledger.updateJobStatus(lifecycle.job(), "OUTCOME_UNKNOWN")) {
                throw new IllegalStateException(
                    "BIM-LW job outcome transition lost its race"
                );
            }
            return Boolean.TRUE;
        };
        if (mac != null || remoteMetadataCaller) inTransaction(safe.claim(), work, false, mac);
        else inTransaction(work);
    }

    public BimLwV2AttemptLifecyclePort forExactMac(ExactPendingIdentity expected, BimLwV2AttemptOwnershipProbe slot) {
        var mac = new MacAttempt(Objects.requireNonNull(expected), Objects.requireNonNull(slot));
        return new BimLwV2AttemptLifecyclePort() {
            @Override public void renewLease(BimLwV2AttemptClaim claim, String owner, long seconds) {
                BimLwV2AttemptLifecycleRepository.this.renewLease(new RenewLeaseCommand(claim, owner, seconds), mac);
            }

            @Override public void failOwnedAttempt(BimLwV2AttemptClaim claim, String owner,
                FailureDisposition disposition, String code, String message) {
                var mapped = switch (Objects.requireNonNull(disposition)) {
                    case RETRYABLE -> AttemptFailureDisposition.RETRYABLE;
                    case FINAL -> AttemptFailureDisposition.FINAL;
                };
                BimLwV2AttemptLifecycleRepository.this.failOwnedAttempt(
                    new FailOwnedAttemptCommand(claim, owner, mapped, code, message), mac);
            }

            @Override public void markOutcomeUnknown(BimLwV2AttemptClaim claim) {
                BimLwV2AttemptLifecycleRepository.this.markOutcomeUnknown(new MarkOutcomeUnknownCommand(claim), false, mac);
            }
        };
    }

    private void requireMacAuthority(MacAttempt mac, BimLwV2AttemptClaim claim) {
        if (mac != null && (macManualRoute == null || macManualRoute.inFlight(mac.expected(), claim, mac.slot())
            != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED)) {
            throw new IllegalStateException("Mac attempt authority is no longer valid");
        }
    }

    private record MacAttempt(ExactPendingIdentity expected, BimLwV2AttemptOwnershipProbe slot) { }

    private LockedLifecycle lockCurrentLifecycle(BimLwV2AttemptClaim claim) {
        TargetScope unlockedScope = ledger.readTargetScope(claim.jobId());
        ledger.lockCanonicalTarget(unlockedScope);
        JobState job = ledger.lockJob(claim.jobId());
        if (job.jobId() != claim.jobId() || !unlockedScope.equals(job.scope())) {
            throw new IllegalStateException(
                "BIM-LW target scope changed while acquiring its canonical lock"
            );
        }
        if (!"RUNNING".equals(job.status())) {
            throw new IllegalStateException("BIM-LW lifecycle job is not RUNNING");
        }
        if (ledger.newestTargetGeneration(job.scope()) != job.targetGeneration()) {
            throw new IllegalStateException("BIM-LW attempt target was superseded");
        }
        AttemptState attempt = ledger.lockAttempt(claim.jobId(), claim.attemptId());
        return new LockedLifecycle(job, attempt);
    }

    private static void verifyOwnedAttempt(
        AttemptState attempt,
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        boolean requireLiveLease
    ) {
        verifyExactFence(attempt, claim);
        if (!OWNED_STATES.contains(attempt.status())) {
            throw new IllegalStateException("BIM-LW attempt is not in an owned state");
        }
        if (!constantTimeEquals(attempt.leaseOwner(), leaseOwner)) {
            throw new IllegalStateException("BIM-LW attempt lease owner does not match");
        }
        if (requireLiveLease && !attempt.leaseValid()) {
            throw new IllegalStateException("BIM-LW attempt lease expired");
        }
    }

    private static void verifyExactFence(
        AttemptState attempt,
        BimLwV2AttemptClaim claim
    ) {
        boolean exact = attempt.attemptId() == claim.attemptId()
            && attempt.jobId() == claim.jobId()
            && attempt.leaseEpoch() == claim.leaseEpoch()
            && constantTimeEquals(attempt.fencingToken(), claim.fencingToken());
        if (!exact) {
            throw new IllegalStateException("BIM-LW attempt fence does not match");
        }
    }

    private static void validateClaim(BimLwV2AttemptClaim claim) {
        if (claim == null
            || claim.attemptId() <= 0L
            || claim.jobId() <= 0L
            || claim.leaseEpoch() <= 0L
            || !isSha256(claim.fencingToken())) {
            throw new IllegalArgumentException("BIM-LW attempt claim is invalid");
        }
    }

    private static String normalizedFailureCode(String value) {
        String code = requiredText(value, 96, "failureCode")
            .toUpperCase(Locale.ROOT);
        if (!FAILURE_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("BIM-LW failure code is invalid");
        }
        return code;
    }

    private static void validateFailureMessage(String value) {
        requiredText(value, 1000, "failureMessage");
    }

    private static String requiredText(String value, int maxLength, String name) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw new IllegalArgumentException("BIM-LW " + name + " is invalid");
        }
        return normalized;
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

    private static boolean constantTimeNullableEquals(
        String left,
        String right
    ) {
        if (left == null || right == null) return left == right;
        return constantTimeEquals(left, right);
    }

    private void inTransaction(Supplier<?> work) {
        Object result = transactions.required(work);
        if (result == null) {
            throw new IllegalStateException(
                "BIM-LW lifecycle transaction returned no result"
            );
        }
    }

    private void inTransaction(BimLwV2AttemptClaim claim, Supplier<?> work, boolean liveLease, MacAttempt mac) {
        if (mac != null) {
            if (temporaryTransactions == null || mac.expected().jobId() != claim.jobId()) {
                throw new IllegalStateException("Mac lifecycle scope does not match the claim");
            }
            Object result = temporaryTransactions.execute(status -> {
                mac.slot().assertOwned();
                return work.get();
            });
            if (result == null) throw new IllegalStateException("Mac lifecycle transaction returned no result");
            return;
        }
        if (jdbc == null) { inTransaction(work); return; }
        Long projectId = jdbc.queryForObject("SELECT project_id FROM visualization_bim_lw_jobs WHERE id=:jobId",
            Map.of("jobId", claim.jobId()), Long.class);
        boolean temporary = temporaryPreview != null ? temporaryPreview.isTemporaryProject(projectId)
            : !jdbc.queryForList("SELECT id FROM core_projects WHERE id=:projectId AND asset_source='TEMPORARY'",
                Map.of("projectId", projectId), Long.class).isEmpty();
        if (!temporary) { inTransaction(work); return; }
        if (temporaryPreview == null) throw new IllegalStateException("Temporary preview policy is required");
        Object result = temporaryTransactions.execute(status -> {
            if (macManualRoute != null && macManualRoute.assignedTo(projectId)) {
                throw new IllegalStateException("Mac attempt requires its exact lifecycle guard");
            }
            var decision = liveLease ? temporaryPreview.assessAttempt(claim.jobId(), claim.attemptId(), true)
                : temporaryPreview.assessOutcomeUnknownAttempt(claim.jobId(), claim.attemptId(), true);
            if (decision != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED) {
                throw new IllegalStateException("Temporary attempt authority is no longer valid");
            }
            return work.get();
        });
        if (result == null) throw new IllegalStateException("Temporary lifecycle transaction returned no result");
    }

    public enum AttemptFailureDisposition {
        RETRYABLE,
        FINAL
    }

    public record RenewLeaseCommand(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        long leaseSeconds
    ) {

        @Override
        public String toString() {
            return "RenewLeaseCommand[claim=" + claim
                + ", leaseOwner=<redacted>"
                + ", leaseSeconds=" + leaseSeconds + "]";
        }
    }

    public record FailOwnedAttemptCommand(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        AttemptFailureDisposition disposition,
        String failureCode,
        String failureMessage
    ) {
        @Override
        public String toString() {
            return "FailOwnedAttemptCommand[claim=" + claim
                + ", leaseOwner=<redacted>"
                + ", disposition=" + disposition
                + ", failureCode=<redacted>, failureMessage=<redacted>]";
        }
    }

    public record MarkOutcomeUnknownCommand(BimLwV2AttemptClaim claim) {}

    @FunctionalInterface
    interface TransactionRunner {
        Object required(Supplier<?> work);
    }

    interface Ledger {
        List<ExpiredAttemptCandidate> findExpiredActiveAttempts(int limit);

        TargetScope readTargetScope(long jobId);

        void lockCanonicalTarget(TargetScope scope);

        JobState lockJob(long jobId);

        long newestTargetGeneration(TargetScope scope);

        AttemptState lockAttempt(long jobId, long attemptId);

        boolean renewLease(
            JobState expectedJob,
            AttemptState expected,
            String leaseOwner,
            long leaseSeconds
        );

        boolean failAttempt(
            JobState expectedJob,
            AttemptState expected,
            String targetStatus,
            String failureCode,
            String failureMessage
        );

        boolean markAttemptOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected
        );

        boolean recoverExpiredAttempt(
            JobState expectedJob,
            AttemptState expected
        );

        boolean updateJobStatus(JobState expected, String targetStatus);
    }

    record TargetScope(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String desiredProfile
    ) {}

    record JobState(
        long jobId,
        String status,
        long targetGeneration,
        TargetScope scope
    ) {
        JobState withStatus(String targetStatus) {
            return new JobState(jobId, targetStatus, targetGeneration, scope);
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

        AttemptState recovered() {
            return new AttemptState(
                attemptId,
                jobId,
                "RETRYABLE_FAILED",
                leaseEpoch + 1L,
                fencingToken,
                null,
                false
            );
        }
    }

    record ExpiredAttemptCandidate(
        long jobId,
        long attemptId,
        String status,
        long leaseEpoch,
        String fencingToken,
        String leaseOwner
    ) {
        boolean matches(AttemptState attempt) {
            return attempt.jobId() == jobId
                && attempt.attemptId() == attemptId
                && Objects.equals(attempt.status(), status)
                && attempt.leaseEpoch() == leaseEpoch
                && constantTimeEquals(attempt.fencingToken(), fencingToken)
                && constantTimeNullableEquals(attempt.leaseOwner(), leaseOwner);
        }
    }

    private record LockedLifecycle(JobState job, AttemptState attempt) {}

    private static final class JdbcLedger implements Ledger {

        private final NamedParameterJdbcTemplate jdbc;

        private JdbcLedger(NamedParameterJdbcTemplate jdbc) {
            this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        }

        @Override
        public List<ExpiredAttemptCandidate> findExpiredActiveAttempts(int limit) {
            return jdbc.query("""
                SELECT attempt.job_id, attempt.id AS attempt_id,
                       attempt.status, attempt.lease_epoch,
                       attempt.fencing_token, attempt.lease_owner
                FROM visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                WHERE job.status = 'RUNNING'
                  AND attempt.status IN ('RUNNING', 'VALIDATING')
                  AND attempt.lease_expires_at IS NOT NULL
                  AND attempt.lease_expires_at <= NOW()
                ORDER BY attempt.lease_expires_at, attempt.id
                LIMIT :limit
                """, Map.of("limit", limit), (row, rowNumber) ->
                new ExpiredAttemptCandidate(
                    row.getLong("job_id"),
                    row.getLong("attempt_id"),
                    row.getString("status"),
                    row.getLong("lease_epoch"),
                    row.getString("fencing_token"),
                    row.getString("lease_owner")
                )
            );
        }

        @Override
        public TargetScope readTargetScope(long jobId) {
            try {
                return jdbc.queryForObject("""
                    SELECT project_id, model_id, file_id, revision_id,
                           source_revision_object_id, source_object_version_id,
                           desired_profile
                    FROM visualization_bim_lw_jobs
                    WHERE id = :jobId
                    """, Map.of("jobId", jobId), (row, rowNumber) -> new TargetScope(
                    row.getLong("project_id"),
                    row.getLong("model_id"),
                    row.getLong("file_id"),
                    row.getLong("revision_id"),
                    row.getLong("source_revision_object_id"),
                    row.getLong("source_object_version_id"),
                    row.getString("desired_profile")
                ));
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException("BIM-LW job does not exist", error);
            }
        }

        @Override
        public void lockCanonicalTarget(TargetScope scope) {
            List<Long> rows = jdbc.queryForList("""
                SELECT id
                FROM data_file_revision_objects
                WHERE project_id = :projectId
                  AND file_id = :fileId
                  AND revision_id = :revisionId
                  AND object_version_id = :sourceObjectVersionId
                  AND id = :sourceRevisionObjectId
                FOR UPDATE
                """, scopeParameters(scope), Long.class);
            if (rows.size() != 1) {
                throw new IllegalStateException(
                    "BIM-LW canonical target scope does not exist"
                );
            }
        }

        @Override
        public JobState lockJob(long jobId) {
            try {
                return jdbc.queryForObject("""
                    SELECT id, status, target_generation,
                           project_id, model_id, file_id, revision_id,
                           source_revision_object_id, source_object_version_id,
                           desired_profile
                    FROM visualization_bim_lw_jobs
                    WHERE id = :jobId
                    FOR UPDATE
                    """, Map.of("jobId", jobId), (row, rowNumber) -> new JobState(
                    row.getLong("id"),
                    row.getString("status"),
                    row.getLong("target_generation"),
                    new TargetScope(
                        row.getLong("project_id"),
                        row.getLong("model_id"),
                        row.getLong("file_id"),
                        row.getLong("revision_id"),
                        row.getLong("source_revision_object_id"),
                        row.getLong("source_object_version_id"),
                        row.getString("desired_profile")
                    )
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
            if (generation == null || generation < 1L) {
                throw new IllegalStateException(
                    "BIM-LW current target generation is missing"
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
                throw new IllegalStateException("BIM-LW attempt does not exist", error);
            }
        }

        @Override
        public boolean renewLease(
            JobState expectedJob,
            AttemptState expected,
            String leaseOwner,
            long leaseSeconds
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                SET attempt.lease_expires_at =
                    DATE_ADD(NOW(), INTERVAL :leaseSeconds SECOND)
                WHERE attempt.id = :attemptId
                  AND attempt.job_id = :jobId
                  AND job.status = 'RUNNING'
                  AND job.target_generation = :targetGeneration
                  AND attempt.status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
                  AND attempt.lease_epoch = :leaseEpoch
                  AND attempt.fencing_token = :fencingToken
                  AND attempt.lease_owner = :leaseOwner
                  AND attempt.lease_expires_at > NOW()
                """, attemptParameters(expected)
                .addValue("targetGeneration", expectedJob.targetGeneration())
                .addValue("leaseOwner", leaseOwner)
                .addValue("leaseSeconds", leaseSeconds)) == 1;
        }

        @Override
        public boolean failAttempt(
            JobState expectedJob,
            AttemptState expected,
            String targetStatus,
            String failureCode,
            String failureMessage
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                SET attempt.status = :targetStatus,
                    attempt.lease_owner = NULL,
                    attempt.lease_expires_at = NULL,
                    attempt.finished_at = NOW(),
                    attempt.failure_code = :failureCode,
                    attempt.failure_message = :failureMessage
                WHERE attempt.id = :attemptId
                  AND attempt.job_id = :jobId
                  AND job.status = 'RUNNING'
                  AND job.target_generation = :targetGeneration
                  AND attempt.status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
                  AND attempt.lease_epoch = :leaseEpoch
                  AND attempt.fencing_token = :fencingToken
                  AND attempt.lease_owner = :leaseOwner
                  AND attempt.lease_expires_at > NOW()
                """, attemptParameters(expected)
                .addValue("targetGeneration", expectedJob.targetGeneration())
                .addValue("leaseOwner", expected.leaseOwner())
                .addValue("targetStatus", targetStatus)
                .addValue("failureCode", failureCode)
                .addValue("failureMessage", failureMessage)) == 1;
        }

        @Override
        public boolean markAttemptOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                SET attempt.status = 'OUTCOME_UNKNOWN',
                    attempt.lease_owner = NULL,
                    attempt.lease_expires_at = NULL,
                    attempt.finished_at = NOW(),
                    attempt.failure_code = 'PUBLICATION_OUTCOME_UNKNOWN',
                    attempt.failure_message =
                        'Publication result requires authoritative reconciliation'
                WHERE attempt.id = :attemptId
                  AND attempt.job_id = :jobId
                  AND job.status = 'RUNNING'
                  AND job.target_generation = :targetGeneration
                  AND attempt.status = 'PUBLISHING'
                  AND attempt.lease_epoch = :leaseEpoch
                  AND attempt.fencing_token = :fencingToken
                """, attemptParameters(expected)
                .addValue("targetGeneration", expectedJob.targetGeneration())) == 1;
        }

        @Override
        public boolean recoverExpiredAttempt(
            JobState expectedJob,
            AttemptState expected
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                SET attempt.status = 'RETRYABLE_FAILED',
                    attempt.lease_epoch = attempt.lease_epoch + 1,
                    attempt.lease_owner = NULL,
                    attempt.lease_expires_at = NULL,
                    attempt.finished_at = NOW(),
                    attempt.failure_code = 'LEASE_EXPIRED',
                    attempt.failure_message =
                        'BIM-LW worker lease expired before completion'
                WHERE attempt.id = :attemptId
                  AND attempt.job_id = :jobId
                  AND job.status = 'RUNNING'
                  AND job.target_generation = :targetGeneration
                  AND attempt.status = :attemptStatus
                  AND attempt.status IN ('RUNNING', 'VALIDATING')
                  AND attempt.lease_epoch = :leaseEpoch
                  AND attempt.fencing_token = :fencingToken
                  AND attempt.lease_owner <=> :leaseOwner
                  AND attempt.lease_expires_at IS NOT NULL
                  AND attempt.lease_expires_at <= NOW()
                """, attemptParameters(expected)
                .addValue("targetGeneration", expectedJob.targetGeneration())
                .addValue("attemptStatus", expected.status())
                .addValue("leaseOwner", expected.leaseOwner())) == 1;
        }

        @Override
        public boolean updateJobStatus(JobState expected, String targetStatus) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_jobs
                SET status = :targetStatus, row_version = row_version + 1
                WHERE id = :jobId
                  AND target_generation = :targetGeneration
                  AND status = 'RUNNING'
                """, Map.of(
                "jobId", expected.jobId(),
                "targetGeneration", expected.targetGeneration(),
                "targetStatus", targetStatus
            )) == 1;
        }

        private static MapSqlParameterSource attemptParameters(
            AttemptState expected
        ) {
            return new MapSqlParameterSource()
                .addValue("attemptId", expected.attemptId())
                .addValue("jobId", expected.jobId())
                .addValue("leaseEpoch", expected.leaseEpoch())
                .addValue("fencingToken", expected.fencingToken());
        }

        private static MapSqlParameterSource scopeParameters(TargetScope scope) {
            return new MapSqlParameterSource()
                .addValue("projectId", scope.projectId())
                .addValue("modelId", scope.modelId())
                .addValue("fileId", scope.fileId())
                .addValue("revisionId", scope.revisionId())
                .addValue("sourceRevisionObjectId", scope.sourceRevisionObjectId())
                .addValue("sourceObjectVersionId", scope.sourceObjectVersionId())
                .addValue("desiredProfile", scope.desiredProfile());
        }
    }
}
