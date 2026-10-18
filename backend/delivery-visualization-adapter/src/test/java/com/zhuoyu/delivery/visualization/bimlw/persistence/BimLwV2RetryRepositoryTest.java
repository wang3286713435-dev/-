package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryCommand;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryResult;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.RetryRequest;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionDecision;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.RetryTarget;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RetryRepository.AttemptState;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RetryRepository.JobState;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RetryRepository.TargetScope;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BimLwV2RetryRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-07-27T08:00:00Z");
    private FakeLedger ledger;
    private BimLwV2RetryRepository repository;

    @BeforeEach
    void setUp() {
        ledger = new FakeLedger();
        repository = new BimLwV2RetryRepository(
            ledger,
            ledger::inTransaction,
            ledger::admit,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void requeuesOnlyDueFailureAfterTheCanonicalLockSequence() {
        var result = repository.requeueDue(request());

        assertThat(result.examined()).isEqualTo(1);
        assertThat(result.requeued()).isEqualTo(1);
        assertThat(ledger.job.status()).isEqualTo("PENDING");
        assertThat(ledger.job.rowVersion()).isEqualTo(8L);
        assertThat(ledger.lockOrder).isEqualTo(
            "find>read-scope>lock-scope>lock-job>newest-generation>admission>lock-attempts>cas"
        );
    }

    @Test
    void cohortRejectionFailsClosedAfterEveryAuthoritativeLock() {
        ledger.admissionDecision = AdmissionDecision.NOT_IN_COHORT;

        var result = repository.requeueDue(request());

        assertThat(result.requeued()).isZero();
        assertThat(ledger.job.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.lockOrder)
            .endsWith("newest-generation>admission")
            .doesNotContain(">cas");
    }

    @Test
    void rolloutPausedAfterCandidateSelectionStillRejectsTheCas() {
        ledger.pauseAfterCandidateSelection = true;

        var result = repository.requeueDue(request());

        assertThat(result.examined()).isEqualTo(1);
        assertThat(result.requeued()).isZero();
        assertThat(ledger.job.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.admissionDecision)
            .isEqualTo(AdmissionDecision.ROLLOUT_PAUSED);
        assertThat(ledger.lockOrder).doesNotContain(">cas");
    }

    @Test
    void explicitRetryUsesTheSameCanonicalLockAdmissionAndCasSequence() {
        var result = repository.requeue(explicitCommand());

        assertThat(result).isEqualTo(ExplicitRetryResult.REQUEUED);
        assertThat(ledger.job.status()).isEqualTo("PENDING");
        assertThat(ledger.lockOrder).isEqualTo(
            "read-scope>lock-scope>lock-job>newest-generation>admission>lock-attempts>cas"
        );
    }

    @Test
    void explicitRetryFailsClosedWhenAdmissionIsPaused() {
        ledger.admissionDecision = AdmissionDecision.ROLLOUT_PAUSED;

        var result = repository.requeue(explicitCommand());

        assertThat(result).isEqualTo(ExplicitRetryResult.NOT_ADMITTED);
        assertThat(ledger.job.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.lockOrder).doesNotContain("lock-attempts", "cas");
    }

    @Test
    void explicitRetryRejectsAChangedExactSourceBeforeAdmission() {
        ExplicitRetryCommand current = explicitCommand();
        ExplicitRetryCommand changed = new ExplicitRetryCommand(
            current.jobId(),
            current.projectId(),
            current.modelId(),
            current.fileId(),
            current.revisionId(),
            current.sourceRevisionObjectId(),
            current.sourceObjectVersionId() + 1,
            current.sourceStorageObjectId(),
            current.sourceChecksum(),
            current.sourceSizeBytes()
        );

        var result = repository.requeue(changed);

        assertThat(result).isEqualTo(ExplicitRetryResult.NOT_RETRYABLE);
        assertThat(ledger.job.status()).isEqualTo("RETRYABLE_FAILED");
        assertThat(ledger.lockOrder).doesNotContain("admission", "cas");
    }

    private ExplicitRetryCommand explicitCommand() {
        TargetScope source = ledger.scope;
        return new ExplicitRetryCommand(
            ledger.job.jobId(),
            source.projectId(),
            source.modelId(),
            source.fileId(),
            source.revisionId(),
            source.sourceRevisionObjectId(),
            source.sourceObjectVersionId(),
            source.sourceStorageObjectId(),
            source.sourceChecksum(),
            source.sourceSizeBytes()
        );
    }

    private static RetryRequest request() {
        return new RetryRequest(
            8,
            3,
            Duration.ofMinutes(1),
            Duration.ofHours(1)
        );
    }

    private final class FakeLedger implements BimLwV2RetryRepository.Ledger {

        private final TargetScope scope = new TargetScope(
            11L,
            21L,
            31L,
            41L,
            51L,
            61L,
            62L,
            "physical-v1",
            "b".repeat(64),
            1024L,
            "application/octet-stream",
            "BIM_VIEW",
            "bim-lw-artifact-set/3",
            "worker-build-1",
            "converter-1",
            "a".repeat(64)
        );
        private JobState job = new JobState(
            71L,
            "RETRYABLE_FAILED",
            2L,
            7L,
            scope
        );
        private List<AttemptState> attempts = new ArrayList<>(List.of(
            new AttemptState(81L, 71L, 1, "RETRYABLE_FAILED", NOW.minusSeconds(120))
        ));
        private String lockOrder = "";
        private AdmissionDecision admissionDecision = AdmissionDecision.ADMITTED;
        private boolean pauseAfterCandidateSelection;

        @Override
        public List<Long> findDueJobIds(
            RetryRequest request,
            Instant now
        ) {
            append("find");
            if (pauseAfterCandidateSelection) {
                admissionDecision = AdmissionDecision.ROLLOUT_PAUSED;
            }
            return List.of(71L);
        }

        @Override
        public TargetScope readTargetScope(long jobId) {
            append("read-scope");
            return scope;
        }

        @Override
        public void lockCanonicalTarget(TargetScope targetScope) {
            append("lock-scope");
        }

        @Override
        public JobState lockJob(long jobId) {
            append("lock-job");
            return job;
        }

        @Override
        public long newestTargetGeneration(TargetScope targetScope) {
            append("newest-generation");
            return 2L;
        }

        @Override
        public List<AttemptState> lockAttempts(long jobId) {
            append("lock-attempts");
            return List.copyOf(attempts);
        }

        @Override
        public boolean requeue(
            JobState expectedJob,
            AttemptState expectedLatestAttempt
        ) {
            append("cas");
            if (!"RETRYABLE_FAILED".equals(job.status())) return false;
            job = new JobState(
                job.jobId(),
                "PENDING",
                job.targetGeneration(),
                job.rowVersion() + 1L,
                job.scope()
            );
            return true;
        }

        private AdmissionSnapshot admit(
            RetryTarget target,
            AdmissionFence expectedFence
        ) {
            append("admission");
            assertThat(expectedFence).isNull();
            assertThat(target.jobId()).isEqualTo(job.jobId());
            assertThat(target.targetGeneration())
                .isEqualTo(job.targetGeneration());
            assertThat(target.sourceObjectVersionId())
                .isEqualTo(scope.sourceObjectVersionId());
            return admissionDecision == AdmissionDecision.ADMITTED
                ? new AdmissionSnapshot(
                    admissionDecision,
                    new AdmissionFence(1L, 1L, 0L, 0L, 2L, 0L)
                )
                : AdmissionSnapshot.rejected(admissionDecision);
        }

        private void append(String operation) {
            lockOrder += lockOrder.isEmpty() ? operation : ">" + operation;
        }

        private Object inTransaction(Supplier<?> work) {
            return work.get();
        }
    }
}
