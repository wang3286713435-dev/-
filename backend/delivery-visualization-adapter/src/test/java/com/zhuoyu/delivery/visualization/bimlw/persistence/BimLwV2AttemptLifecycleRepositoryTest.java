package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.AttemptFailureDisposition;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.AttemptState;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.ExpiredAttemptCandidate;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.FailOwnedAttemptCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.JobState;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.Ledger;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.MarkOutcomeUnknownCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.RenewLeaseCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository.TargetScope;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BimLwV2AttemptLifecycleRepositoryTest {

    private static final String FENCE = "f".repeat(64);
    private static final TargetScope SCOPE = new TargetScope(
        11L, 21L, 31L, 41L, 51L, 61L, "BIM_VIEW"
    );

    private FakeLedger ledger;
    private BimLwV2AttemptLifecycleRepository repository;

    @BeforeEach
    void setUp() {
        ledger = new FakeLedger();
        repository = new BimLwV2AttemptLifecycleRepository(
            ledger,
            ledger::inTransaction
        );
    }

    @Test
    void renewsOnlyTheExactLiveOwnedAttemptOfTheCurrentGeneration() {
        repository.renewLease(new RenewLeaseCommand(claim(), "worker-a", 90L));

        assertThat(ledger.renewedLeaseSeconds).isEqualTo(90L);
        assertThat(ledger.attempt.status()).isEqualTo("VALIDATING");
        assertThat(ledger.lockOrder).isEqualTo(
            "read-scope>lock-scope>lock-job>newest-generation>lock-attempt>renew"
        );
    }

    @Test
    void renewLeaseCommandDoesNotExposeItsOwner() {
        String owner = "candidate-worker-private-owner";

        assertThat(new RenewLeaseCommand(claim(), owner, 90L).toString())
            .contains("leaseOwner=<redacted>")
            .doesNotContain(owner, FENCE);
    }

    @Test
    void renewsRunningValidatingAndPublishingAttempts() {
        for (String status : new String[] {"RUNNING", "VALIDATING", "PUBLISHING"}) {
            setUp();
            ledger.attempt = ledger.attempt.withStatus(status);

            repository.renewLease(new RenewLeaseCommand(claim(), "worker-a", 90L));

            assertThat(ledger.renewedLeaseSeconds).isEqualTo(90L);
        }
    }

    @Test
    void rejectsOldFenceExpiredLeaseAndSupersededGeneration() {
        assertThatThrownBy(() -> repository.renewLease(new RenewLeaseCommand(
            new BimLwV2AttemptClaim(81L, 71L, 7L, "e".repeat(64)),
            "worker-a",
            90L
        ))).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fence");

        ledger.attempt = ledger.attempt.withLeaseValid(false);
        assertThatThrownBy(() -> repository.renewLease(new RenewLeaseCommand(
            claim(), "worker-a", 90L
        ))).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease");

        ledger.attempt = ledger.attempt.withLeaseValid(true);
        ledger.newestGeneration = 3L;
        assertThatThrownBy(() -> repository.renewLease(new RenewLeaseCommand(
            claim(), "worker-a", 90L
        ))).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("superseded");
    }

    @Test
    void rejectsWrongOwnerAndNonRunningJobDuringRenewal() {
        assertThatThrownBy(() -> repository.renewLease(new RenewLeaseCommand(
            claim(), "worker-b", 90L
        ))).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("owner");

        ledger.job = ledger.job.withStatus("READY");
        assertThatThrownBy(() -> repository.renewLease(new RenewLeaseCommand(
            claim(), "worker-a", 90L
        ))).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("RUNNING");
    }

    @Test
    void atomicallyMarksAnOwnedAttemptAndItsJobRetryableFailed() {
        repository.failOwnedAttempt(new FailOwnedAttemptCommand(
            claim(),
            "worker-a",
            AttemptFailureDisposition.RETRYABLE,
            "WORKER_TEMPORARILY_UNAVAILABLE",
            "Worker stopped before validation completed"
        ));

        assertThat(ledger.attempt.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.job.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.attempt.leaseOwner()).isNull();
        assertThat(ledger.attempt.leaseValid()).isFalse();
        assertThat(ledger.finished).isTrue();
        assertThat(ledger.failureCode).isEqualTo("WORKER_TEMPORARILY_UNAVAILABLE");
        assertThat(ledger.failureMessage)
            .isEqualTo(
                "BIM-LW processing failed (WORKER_TEMPORARILY_UNAVAILABLE)"
            );
    }

    @Test
    void atomicallyMarksAnOwnedAttemptAndItsJobFinalFailed() {
        repository.failOwnedAttempt(new FailOwnedAttemptCommand(
            claim(),
            "worker-a",
            AttemptFailureDisposition.FINAL,
            "UNSUPPORTED_MODEL",
            "The model cannot be processed by an enabled provider"
        ));

        assertThat(ledger.attempt.status()).isEqualTo("FINAL_FAILED");
        assertThat(ledger.job.status()).isEqualTo("FINAL_FAILED");
    }

    @Test
    void failureTransitionRejectsAnExpiredLease() {
        ledger.attempt = ledger.attempt.withLeaseValid(false);

        assertThatThrownBy(() -> repository.failOwnedAttempt(
            new FailOwnedAttemptCommand(
                claim(),
                "worker-a",
                AttemptFailureDisposition.RETRYABLE,
                "TRANSIENT_FAILURE",
                "Temporary worker failure"
            )
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease");

        assertThat(ledger.attempt.status()).isEqualTo("VALIDATING");
        assertThat(ledger.job.status()).isEqualTo("RUNNING");
    }

    @Test
    void recoversOneExpiredRunningAttemptAndReturnsItsJobToPending() {
        ledger.attempt = ledger.attempt
            .withStatus("RUNNING")
            .withLeaseValid(false);

        assertThat(repository.recoverExpiredAttempts(10)).isEqualTo(1);

        assertThat(ledger.attempt.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(8L);
        assertThat(ledger.attempt.leaseOwner()).isNull();
        assertThat(ledger.job.status()).isEqualTo("PENDING");
        assertThat(ledger.failureCode).isEqualTo("LEASE_EXPIRED");
    }

    @Test
    void neverRequeuesAnExpiredPublishingAttemptWithoutReconciliation() {
        ledger.attempt = ledger.attempt
            .withStatus("PUBLISHING")
            .withLeaseValid(false);

        assertThat(repository.recoverExpiredAttempts(10)).isZero();

        assertThat(ledger.attempt.status()).isEqualTo("PUBLISHING");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(7L);
        assertThat(ledger.job.status()).isEqualTo("RUNNING");
    }

    @Test
    void neverRecoversAStillValidLease() {
        ledger.attempt = ledger.attempt.withStatus("RUNNING");

        assertThat(repository.recoverExpiredAttempts(10)).isZero();

        assertThat(ledger.attempt.status()).isEqualTo("RUNNING");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(7L);
        assertThat(ledger.job.status()).isEqualTo("RUNNING");
    }

    @Test
    void recoversAnExpiredActiveAttemptEvenIfItsOwnerWasAlreadyCleared() {
        ledger.attempt = ledger.attempt
            .withStatus("RUNNING")
            .withLeaseOwner(null)
            .withLeaseValid(false);

        assertThat(repository.recoverExpiredAttempts(1)).isEqualTo(1);

        assertThat(ledger.attempt.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(8L);
        assertThat(ledger.job.status()).isEqualTo("PENDING");
    }

    @Test
    void concurrentRecoveryHasExactlyOneWinnerAndIsIdempotent() throws Exception {
        ledger.attempt = ledger.attempt
            .withStatus("VALIDATING")
            .withLeaseValid(false);
        ledger.recoveryCandidateBarrier = new CyclicBarrier(2);
        var other = new BimLwV2AttemptLifecycleRepository(
            ledger,
            ledger::inTransaction
        );

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> repository.recoverExpiredAttempts(1));
            var second = executor.submit(() -> other.recoverExpiredAttempts(1));

            assertThat(first.get(5, TimeUnit.SECONDS)
                + second.get(5, TimeUnit.SECONDS)).isEqualTo(1);
        }

        ledger.recoveryCandidateBarrier = null;
        assertThat(ledger.attempt.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(8L);
        assertThat(ledger.job.status()).isEqualTo("PENDING");
        assertThat(repository.recoverExpiredAttempts(1)).isZero();
    }

    @Test
    void rollsBackExpiredAttemptWhenReturningTheJobToPendingLosesItsRace() {
        ledger.attempt = ledger.attempt
            .withStatus("RUNNING")
            .withLeaseValid(false);
        ledger.failJobTransition = true;

        assertThatThrownBy(() -> repository.recoverExpiredAttempts(1))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("job recovery");

        assertThat(ledger.attempt.status()).isEqualTo("RUNNING");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(7L);
        assertThat(ledger.attempt.leaseOwner()).isEqualTo("worker-a");
        assertThat(ledger.job.status()).isEqualTo("RUNNING");
    }

    @Test
    void oldClaimCannotRegainOwnershipAfterExpiredAttemptIsFenced() {
        ledger.attempt = ledger.attempt
            .withStatus("RUNNING")
            .withLeaseValid(false);
        repository.recoverExpiredAttempts(1);
        ledger.job = ledger.job.withStatus("RUNNING");

        assertThatThrownBy(() -> repository.renewLease(
            new RenewLeaseCommand(claim(), "worker-a", 90L)
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fence");
        assertThatThrownBy(() -> repository.failOwnedAttempt(
            new FailOwnedAttemptCommand(
                claim(),
                "worker-a",
                AttemptFailureDisposition.RETRYABLE,
                "LATE_WORKER",
                "late worker must stay fenced"
            )
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fence");
        assertThatThrownBy(() -> repository.markOutcomeUnknown(
            new MarkOutcomeUnknownCommand(claim())
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fence");
    }

    @Test
    void redactsPhysicalLocationsAndCredentialsBeforePersistingFailure() {
        repository.failOwnedAttempt(new FailOwnedAttemptCommand(
            claim(),
            "worker-a",
            AttemptFailureDisposition.RETRYABLE,
            "OBJECT_READ_FAILED",
            "s3://secret-bucket/private/key.ifc password=hunter2 /srv/models/a.ifc"
        ));

        assertThat(ledger.failureMessage)
            .isEqualTo("BIM-LW processing failed (OBJECT_READ_FAILED)")
            .doesNotContain("bucket", "key.ifc", "hunter2", "/srv");
        assertThat(new FailOwnedAttemptCommand(
            claim(),
            "worker-a",
            AttemptFailureDisposition.RETRYABLE,
            "OBJECT_READ_FAILED",
            "sensitive detail"
        ).toString()).doesNotContain(FENCE, "sensitive detail");
    }

    @Test
    void failOwnedCommandDoesNotExposeItsOwner() {
        String owner = "candidate-worker-private-owner";

        assertThat(new FailOwnedAttemptCommand(
            claim(),
            owner,
            AttemptFailureDisposition.RETRYABLE,
            "OBJECT_READ_FAILED",
            "sensitive detail"
        ).toString())
            .contains("leaseOwner=<redacted>")
            .doesNotContain(owner, FENCE, "sensitive detail");
    }

    @Test
    void rollsBackAttemptFailureWhenTheJobTransitionLosesItsRace() {
        ledger.failJobTransition = true;

        assertThatThrownBy(() -> repository.failOwnedAttempt(
            new FailOwnedAttemptCommand(
                claim(),
                "worker-a",
                AttemptFailureDisposition.RETRYABLE,
                "TRANSIENT_FAILURE",
                "Temporary worker failure"
            )
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("job");

        assertThat(ledger.attempt.status()).isEqualTo("VALIDATING");
        assertThat(ledger.job.status()).isEqualTo("RUNNING");
        assertThat(ledger.attempt.leaseOwner()).isEqualTo("worker-a");
        assertThat(ledger.finished).isFalse();
    }

    @Test
    void marksPublishingOutcomeUnknownEvenWhenTheLeaseJustExpired() {
        ledger.attempt = ledger.attempt
            .withStatus("PUBLISHING")
            .withLeaseValid(false);

        repository.markOutcomeUnknown(new MarkOutcomeUnknownCommand(claim()));

        assertThat(ledger.attempt.status()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(ledger.job.status()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(ledger.attempt.leaseOwner()).isNull();
        assertThat(ledger.finished).isTrue();
    }

    @Test
    void outcomeUnknownRejectsNonPublishingReadyOrSupersededState() {
        assertThatThrownBy(() -> repository.markOutcomeUnknown(
            new MarkOutcomeUnknownCommand(claim())
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("PUBLISHING");

        ledger.attempt = ledger.attempt.withStatus("PUBLISHING");
        ledger.job = ledger.job.withStatus("READY");
        assertThatThrownBy(() -> repository.markOutcomeUnknown(
            new MarkOutcomeUnknownCommand(claim())
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("RUNNING");

        ledger.job = ledger.job.withStatus("RUNNING");
        ledger.attempt = ledger.attempt.withStatus("SUPERSEDED");
        assertThatThrownBy(() -> repository.markOutcomeUnknown(
            new MarkOutcomeUnknownCommand(claim())
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("PUBLISHING");
    }

    @Test
    void outcomeUnknownRejectsAStaleFence() {
        ledger.attempt = ledger.attempt.withStatus("PUBLISHING");

        assertThatThrownBy(() -> repository.markOutcomeUnknown(
            new MarkOutcomeUnknownCommand(new BimLwV2AttemptClaim(
                81L,
                71L,
                7L,
                "e".repeat(64)
            ))
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fence");

        assertThat(ledger.attempt.status()).isEqualTo("PUBLISHING");
        assertThat(ledger.job.status()).isEqualTo("RUNNING");
    }

    @Test
    void rollsBackOutcomeUnknownWhenTheJobTransitionLosesItsRace() {
        ledger.attempt = ledger.attempt.withStatus("PUBLISHING");
        ledger.failJobTransition = true;

        assertThatThrownBy(() -> repository.markOutcomeUnknown(
            new MarkOutcomeUnknownCommand(claim())
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("job");

        assertThat(ledger.attempt.status()).isEqualTo("PUBLISHING");
        assertThat(ledger.job.status()).isEqualTo("RUNNING");
    }

    @Test
    void jdbcContractUsesIndependentReadCommittedTransactionsAndExactCasPredicates()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2AttemptLifecycleRepository.java"
        ));

        assertThat(source)
            .contains("TransactionDefinition.PROPAGATION_REQUIRES_NEW")
            .contains("TransactionDefinition.ISOLATION_READ_COMMITTED")
            .contains("attempt.id = :attemptId")
            .contains("attempt.job_id = :jobId")
            .contains("attempt.lease_epoch = :leaseEpoch")
            .contains("attempt.fencing_token = :fencingToken")
            .contains("attempt.lease_owner = :leaseOwner")
            .contains("attempt.lease_expires_at > NOW()")
            .contains("MAX(target_generation)")
            .contains("status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')")
            .contains("status = 'PUBLISHING'")
            .contains(
                "AND attempt.status IN ('RUNNING', 'VALIDATING')\n"
                    + "                  AND attempt.lease_expires_at IS NOT NULL"
            )
            .contains(
                "AND attempt.status = :attemptStatus\n"
                    + "                  AND attempt.status IN "
                    + "('RUNNING', 'VALIDATING')"
            )
            .contains("attempt.lease_epoch = attempt.lease_epoch + 1")
            .contains("attempt.lease_owner <=> :leaseOwner")
            .contains("attempt.lease_expires_at <= NOW()")
            .doesNotContain("bucket_name", "object_key", "storage_path", "access_key");
    }

    private static BimLwV2AttemptClaim claim() {
        return new BimLwV2AttemptClaim(81L, 71L, 7L, FENCE);
    }

    private static final class FakeLedger implements Ledger {

        private JobState job = new JobState(71L, "RUNNING", 2L, SCOPE);
        private AttemptState attempt = new AttemptState(
            81L,
            71L,
            "VALIDATING",
            7L,
            FENCE,
            "worker-a",
            true
        );
        private long newestGeneration = 2L;
        private long renewedLeaseSeconds;
        private boolean failJobTransition;
        private boolean finished;
        private String failureCode;
        private String failureMessage;
        private String lockOrder = "";
        private CyclicBarrier recoveryCandidateBarrier;

        @Override
        public java.util.List<ExpiredAttemptCandidate> findExpiredActiveAttempts(
            int limit
        ) {
            step("find-expired");
            if (attempt.leaseValid()
                || !java.util.Set.of("RUNNING", "VALIDATING")
                    .contains(attempt.status())
                || !"RUNNING".equals(job.status())) {
                return java.util.List.of();
            }
            ExpiredAttemptCandidate candidate = new ExpiredAttemptCandidate(
                job.jobId(),
                attempt.attemptId(),
                attempt.status(),
                attempt.leaseEpoch(),
                attempt.fencingToken(),
                attempt.leaseOwner()
            );
            if (recoveryCandidateBarrier != null) {
                try {
                    recoveryCandidateBarrier.await(5, TimeUnit.SECONDS);
                } catch (Exception error) {
                    throw new IllegalStateException("test recovery barrier failed", error);
                }
            }
            return java.util.List.of(candidate);
        }

        private void step(String value) {
            lockOrder = lockOrder.isEmpty() ? value : lockOrder + ">" + value;
        }

        private synchronized Object inTransaction(
            java.util.function.Supplier<?> work
        ) {
            Snapshot before = snapshot();
            try {
                return work.get();
            } catch (RuntimeException error) {
                restore(before);
                throw error;
            }
        }

        @Override
        public TargetScope readTargetScope(long jobId) {
            step("read-scope");
            return SCOPE;
        }

        @Override
        public void lockCanonicalTarget(TargetScope scope) {
            step("lock-scope");
            if (!SCOPE.equals(scope)) throw new IllegalStateException("scope mismatch");
        }

        @Override
        public JobState lockJob(long jobId) {
            step("lock-job");
            return job;
        }

        @Override
        public long newestTargetGeneration(TargetScope scope) {
            step("newest-generation");
            return newestGeneration;
        }

        @Override
        public AttemptState lockAttempt(long jobId, long attemptId) {
            step("lock-attempt");
            return attempt;
        }

        @Override
        public boolean renewLease(
            JobState expectedJob,
            AttemptState expected,
            String leaseOwner,
            long leaseSeconds
        ) {
            step("renew");
            renewedLeaseSeconds = leaseSeconds;
            return true;
        }

        @Override
        public boolean failAttempt(
            JobState expectedJob,
            AttemptState expected,
            String targetStatus,
            String failureCode,
            String failureMessage
        ) {
            step("fail-attempt");
            attempt = attempt.withStatus(targetStatus)
                .withLeaseOwner(null)
                .withLeaseValid(false);
            finished = true;
            this.failureCode = failureCode;
            this.failureMessage = failureMessage;
            return true;
        }

        @Override
        public boolean markAttemptOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected
        ) {
            step("unknown-attempt");
            attempt = attempt.withStatus("OUTCOME_UNKNOWN")
                .withLeaseOwner(null)
                .withLeaseValid(false);
            finished = true;
            return true;
        }

        @Override
        public boolean recoverExpiredAttempt(
            JobState expectedJob,
            AttemptState expected
        ) {
            step("recover-attempt");
            if (attempt.leaseValid()) return false;
            attempt = attempt.recovered();
            finished = true;
            failureCode = "LEASE_EXPIRED";
            failureMessage = "BIM-LW worker lease expired before completion";
            return true;
        }

        @Override
        public boolean updateJobStatus(JobState expected, String targetStatus) {
            step("update-job");
            if (failJobTransition) return false;
            job = job.withStatus(targetStatus);
            return true;
        }

        private Snapshot snapshot() {
            return new Snapshot(
                job,
                attempt,
                renewedLeaseSeconds,
                finished,
                failureCode,
                failureMessage,
                lockOrder
            );
        }

        private void restore(Snapshot snapshot) {
            job = snapshot.job();
            attempt = snapshot.attempt();
            renewedLeaseSeconds = snapshot.renewedLeaseSeconds();
            finished = snapshot.finished();
            failureCode = snapshot.failureCode();
            failureMessage = snapshot.failureMessage();
            lockOrder = snapshot.lockOrder();
        }
    }

    private record Snapshot(
        JobState job,
        AttemptState attempt,
        long renewedLeaseSeconds,
        boolean finished,
        String failureCode,
        String failureMessage,
        String lockOrder
    ) {
        private Snapshot {
            Objects.requireNonNull(job, "job");
            Objects.requireNonNull(attempt, "attempt");
        }
    }
}
