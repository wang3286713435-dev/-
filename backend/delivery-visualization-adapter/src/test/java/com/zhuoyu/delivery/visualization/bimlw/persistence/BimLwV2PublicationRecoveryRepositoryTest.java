package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository.ArtifactSetState;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository.AttemptState;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository.BatchBinding;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository.ClaimRecoveryCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository.JobState;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository.Ledger;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository.PromoteCompletedCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository.TargetScope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BimLwV2PublicationRecoveryRepositoryTest {

    private static final String OLD_FENCE = "a".repeat(64);
    private static final String NEW_FENCE = "b".repeat(64);
    private static final String BATCH = "bimbatch_" + "c".repeat(64);
    private static final String ATTEMPT = "bimattempt_" + "d".repeat(64);
    private static final String COMMAND = "bimcmd_" + "e".repeat(64);
    private static final TargetScope SCOPE = new TargetScope(
        11L, 21L, 31L, 41L, 51L, 61L, 62L, "physical-v1",
        "f".repeat(64), 1024L, "application/octet-stream", "BIM_VIEW"
    );

    private FakeLedger ledger;
    private BimLwV2PublicationRecoveryRepository repository;

    @BeforeEach
    void setUp() {
        ledger = new FakeLedger();
        repository = new BimLwV2PublicationRecoveryRepository(
            ledger,
            ledger::inTransaction
        );
    }

    @Test
    void atomicallyClaimsExpiredPublishingAsLeasedOutcomeUnknown() {
        var recovery = repository.claimOutcomeUnknown(command());

        assertThat(recovery.claim().jobId()).isEqualTo(71L);
        assertThat(recovery.claim().attemptId()).isEqualTo(81L);
        assertThat(recovery.claim().leaseEpoch()).isEqualTo(8L);
        assertThat(recovery.claim().fencingToken()).isEqualTo(NEW_FENCE);
        assertThat(recovery.leaseOwner()).isEqualTo("recovery-a");
        assertThat(recovery.artifactSetId()).isEqualTo(91L);
        assertThat(recovery.batchCommand().batchHandle().value()).isEqualTo(BATCH);
        assertThat(recovery.batchCommand().attemptHandle().value())
            .isEqualTo(ATTEMPT);
        assertThat(recovery.batchCommand().idempotencyKey().value())
            .isEqualTo(COMMAND);
        assertThat(ledger.job.status()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(ledger.attempt.status()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(8L);
        assertThat(ledger.attempt.fencingToken()).isEqualTo(NEW_FENCE);
        assertThat(ledger.attempt.leaseOwner()).isEqualTo("recovery-a");
        assertThat(ledger.attempt.leaseValid()).isTrue();
    }

    @Test
    void reclaimsOnlyAnExpiredOrUnownedOutcomeUnknownAttempt() {
        ledger.job = ledger.job.withStatus("OUTCOME_UNKNOWN");
        ledger.attempt = ledger.attempt
            .withStatus("OUTCOME_UNKNOWN")
            .withLeaseOwner(null)
            .withLeaseValid(false);

        var recovery = repository.claimOutcomeUnknown(command());

        assertThat(recovery.claim().leaseEpoch()).isEqualTo(8L);
        assertThat(ledger.job.status()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(ledger.attempt.status()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(ledger.attempt.leaseOwner()).isEqualTo("recovery-a");
    }

    @Test
    void normalizesTheLeaseOwnerBeforeClaimAndPromotion() {
        ClaimRecoveryCommand command = new ClaimRecoveryCommand(
            71L,
            81L,
            "  recovery-a  ",
            NEW_FENCE,
            300L
        );

        var recovery = repository.claimOutcomeUnknown(command);
        repository.promoteCompletedBatch(
            new PromoteCompletedCommand(recovery)
        );

        assertThat(recovery.leaseOwner()).isEqualTo("recovery-a");
        assertThat(ledger.attempt.leaseOwner()).isEqualTo("recovery-a");
        assertThat(ledger.attempt.status()).isEqualTo("PUBLISHING");
    }

    @Test
    void refusesToStealALivePublishingOrRecoveryLease() {
        ledger.attempt = ledger.attempt.withLeaseValid(true);
        assertThatThrownBy(() -> repository.claimOutcomeUnknown(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease");

        ledger.job = ledger.job.withStatus("OUTCOME_UNKNOWN");
        ledger.attempt = ledger.attempt.withStatus("OUTCOME_UNKNOWN");
        assertThatThrownBy(() -> repository.claimOutcomeUnknown(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease");
    }

    @Test
    void refusesSupersededOrIncompletePublicationEvidence() {
        ledger.newestGeneration = 3L;
        assertThatThrownBy(() -> repository.claimOutcomeUnknown(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("superseded");

        ledger.newestGeneration = 2L;
        ledger.artifact = ledger.artifact.withStatus("STAGING");
        assertThatThrownBy(() -> repository.claimOutcomeUnknown(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("artifact");

        ledger.artifact = ledger.artifact.withStatus("VALIDATING");
        ledger.batch = ledger.batch.withAttemptId(82L);
        assertThatThrownBy(() -> repository.claimOutcomeUnknown(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("batch");
    }

    @Test
    void rollsBackClaimWhenJobUnknownTransitionLosesItsRace() {
        ledger.failJobTransition = true;

        assertThatThrownBy(() -> repository.claimOutcomeUnknown(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("job");

        assertThat(ledger.job.status()).isEqualTo("RUNNING");
        assertThat(ledger.attempt.status()).isEqualTo("PUBLISHING");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(7L);
        assertThat(ledger.attempt.fencingToken()).isEqualTo(OLD_FENCE);
    }

    @Test
    void promotesOnlyTheExactLiveReconciledLeaseBackToPublishing() {
        var recovery = repository.claimOutcomeUnknown(command());

        var claim = repository.promoteCompletedBatch(
            new PromoteCompletedCommand(recovery)
        );

        assertThat(claim).isEqualTo(recovery.claim());
        assertThat(ledger.job.status()).isEqualTo("RUNNING");
        assertThat(ledger.attempt.status()).isEqualTo("PUBLISHING");
        assertThat(ledger.attempt.leaseOwner()).isEqualTo("recovery-a");
        assertThat(ledger.attempt.leaseEpoch()).isEqualTo(8L);
    }

    @Test
    void promotionRejectsExpiredOrReplacedRecoveryFence() {
        var recovery = repository.claimOutcomeUnknown(command());
        ledger.attempt = ledger.attempt.withLeaseValid(false);

        assertThatThrownBy(() -> repository.promoteCompletedBatch(
            new PromoteCompletedCommand(recovery)
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease");

        ledger.attempt = ledger.attempt
            .withLeaseValid(true)
            .withFencingToken("f".repeat(64));
        assertThatThrownBy(() -> repository.promoteCompletedBatch(
            new PromoteCompletedCommand(recovery)
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fence");
    }

    @Test
    void promotionRollsBackWhenJobRunningTransitionLosesItsRace() {
        var recovery = repository.claimOutcomeUnknown(command());
        ledger.failJobTransition = true;

        assertThatThrownBy(() -> repository.promoteCompletedBatch(
            new PromoteCompletedCommand(recovery)
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("job");

        assertThat(ledger.job.status()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(ledger.attempt.status()).isEqualTo("OUTCOME_UNKNOWN");
    }

    @Test
    void jdbcContractUsesShortReadCommittedTransactionsAndExactCasPredicates()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2PublicationRecoveryRepository.java"
        ));

        assertThat(source)
            .contains("TransactionDefinition.PROPAGATION_REQUIRES_NEW")
            .contains("TransactionDefinition.ISOLATION_READ_COMMITTED")
            .contains("attempt.id = :attemptId")
            .contains("attempt.job_id = :jobId")
            .contains("attempt.lease_epoch = :leaseEpoch")
            .contains("attempt.fencing_token = :fencingToken")
            .contains("attempt.lease_expires_at <= NOW()")
            .contains("attempt.status = 'OUTCOME_UNKNOWN'")
            .contains("attempt.lease_expires_at > NOW()")
            .contains("job.target_generation = :targetGeneration")
            .contains("artifact.status = 'VALIDATING'")
            .contains("batch.batch_handle = :batchHandle")
            .doesNotContain("bucket =", "object_key =", "access_key");
    }

    private static ClaimRecoveryCommand command() {
        return new ClaimRecoveryCommand(
            71L,
            81L,
            "recovery-a",
            NEW_FENCE,
            300L
        );
    }

    private static final class FakeLedger implements Ledger {

        private JobState job = new JobState(71L, "RUNNING", 2L, 5L, SCOPE);
        private AttemptState attempt = new AttemptState(
            81L,
            71L,
            "PUBLISHING",
            7L,
            OLD_FENCE,
            "worker-old",
            false
        );
        private BatchBinding batch = new BatchBinding(
            81L, 71L, BATCH, ATTEMPT, COMMAND
        );
        private ArtifactSetState artifact = new ArtifactSetState(
            91L, 71L, 81L, "VALIDATING"
        );
        private long newestGeneration = 2L;
        private boolean failJobTransition;

        private Object inTransaction(java.util.function.Supplier<?> work) {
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
            return SCOPE;
        }

        @Override
        public void lockCanonicalTarget(TargetScope scope) {
            if (!SCOPE.equals(scope)) throw new IllegalStateException("scope");
        }

        @Override
        public JobState lockJob(long jobId) {
            return job;
        }

        @Override
        public long newestTargetGeneration(TargetScope scope) {
            return newestGeneration;
        }

        @Override
        public AttemptState lockAttempt(long jobId, long attemptId) {
            return attempt;
        }

        @Override
        public BatchBinding lockBatch(
            long jobId,
            long attemptId,
            com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort.V2BatchCommand expectedBatch
        ) {
            if (expectedBatch != null) {
                var actual = batch.batchCommand();
                if (!actual.batchHandle().equals(expectedBatch.batchHandle())
                    || !actual.attemptHandle().equals(expectedBatch.attemptHandle())
                    || !actual.idempotencyKey().equals(expectedBatch.idempotencyKey())) {
                    return null;
                }
            }
            return batch;
        }

        @Override
        public ArtifactSetState lockArtifactSet(long jobId, long attemptId) {
            return artifact;
        }

        @Override
        public boolean claimExpiredPublishing(
            JobState expectedJob,
            AttemptState expected,
            String owner,
            String fence,
            long leaseSeconds
        ) {
            attempt = attempt.claimed(owner, fence);
            return true;
        }

        @Override
        public boolean reclaimOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected,
            String owner,
            String fence,
            long leaseSeconds
        ) {
            attempt = attempt.claimed(owner, fence);
            return true;
        }

        @Override
        public boolean updateJobStatus(
            JobState expected,
            String expectedStatus,
            String targetStatus
        ) {
            if (failJobTransition) return false;
            if (!job.status().equals(expectedStatus)) return false;
            job = job.withStatus(targetStatus).nextVersion();
            return true;
        }

        @Override
        public boolean promoteOutcomeUnknown(
            JobState expectedJob,
            AttemptState expected
        ) {
            attempt = attempt.withStatus("PUBLISHING");
            return true;
        }

        private Snapshot snapshot() {
            return new Snapshot(job, attempt, batch, artifact);
        }

        private void restore(Snapshot snapshot) {
            job = snapshot.job();
            attempt = snapshot.attempt();
            batch = snapshot.batch();
            artifact = snapshot.artifact();
        }
    }

    private record Snapshot(
        JobState job,
        AttemptState attempt,
        BatchBinding batch,
        ArtifactSetState artifact
    ) {
        private Snapshot {
            Objects.requireNonNull(job, "job");
            Objects.requireNonNull(attempt, "attempt");
            Objects.requireNonNull(batch, "batch");
            Objects.requireNonNull(artifact, "artifact");
        }
    }
}
