package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class StorageObjectificationQueuePolicyTest {

    private final StorageObjectificationQueuePolicy policy = new StorageObjectificationQueuePolicy();

    @Test
    void classifiesTemporaryObjectStoreFailureForAutomaticRetry() {
        StorageObjectificationQueuePolicy.FailureDecision decision =
            policy.classify("STORAGE_MIGRATION_UPLOAD_FAILED");

        assertThat(decision.failureCategory()).isEqualTo("OBJECT_STORE_TEMPORARY");
        assertThat(decision.retryDisposition()).isEqualTo("AUTO_RETRY");
    }

    @Test
    void classifiesUnreadableSourceForGovernanceWithoutAutomaticRetry() {
        StorageObjectificationQueuePolicy.FailureDecision decision =
            policy.classify("ASSET_FILE_NOT_READABLE");

        assertThat(decision.failureCategory()).isEqualTo("SOURCE_UNREADABLE");
        assertThat(decision.retryDisposition()).isEqualTo("GOVERNANCE_REQUIRED");
    }

    @Test
    void appliesApprovedAutomaticRetryBackoffSequence() {
        Instant failedAt = Instant.parse("2026-07-18T00:00:00Z");

        assertThat(policy.nextRetryAt(failedAt, 1)).isEqualTo(failedAt.plusSeconds(15));
        assertThat(policy.nextRetryAt(failedAt, 2)).isEqualTo(failedAt.plusSeconds(60));
        assertThat(policy.nextRetryAt(failedAt, 3)).isEqualTo(failedAt.plusSeconds(300));
        assertThat(policy.nextRetryAt(failedAt, 4)).isNull();
    }

    @Test
    void derivesTerminalJobStatusFromFailuresAndContinuationPolicy() {
        assertThat(policy.terminalJobStatus(0, true)).isEqualTo("COMPLETED");
        assertThat(policy.terminalJobStatus(2, true)).isEqualTo("COMPLETED_WITH_FAILURES");
        assertThat(policy.terminalJobStatus(2, false)).isEqualTo("FAILED");
    }

    @Test
    void exemptsFirstBatchAndOpensCircuitAtApprovedThresholds() {
        assertThat(policy.evaluateCircuit(0, 3, 20).open()).isFalse();
        assertThat(policy.evaluateCircuit(1, 2, 19).open()).isFalse();
        assertThat(policy.evaluateCircuit(2, 3, 3).reason()).isEqualTo("CONSECUTIVE_ALL_FAILED_BATCHES");
        assertThat(policy.evaluateCircuit(1, 1, 20).reason()).isEqualTo("SAME_CATEGORY_TERMINAL_FAILURES");
    }

    @Test
    void treatsSizeAndChecksumVerificationFailuresAsRecoverableIntegrityFailures() {
        assertThat(policy.classify("STORAGE_MIGRATION_VERIFY_FAILED"))
            .isEqualTo(new StorageObjectificationQueuePolicy.FailureDecision("INTEGRITY_CHECK", "AUTO_RETRY"));
        assertThat(policy.classify("STORAGE_MIGRATION_CHECKSUM_FAILED"))
            .isEqualTo(new StorageObjectificationQueuePolicy.FailureDecision("INTEGRITY_CHECK", "AUTO_RETRY"));
    }

    @Test
    void retriesChangedSourceSnapshotsWithoutPublishingThem() {
        assertThat(policy.classify("STORAGE_SOURCE_SNAPSHOT_CHANGED"))
            .isEqualTo(new StorageObjectificationQueuePolicy.FailureDecision(
                "SOURCE_CHANGED", "AUTO_RETRY"));
        assertThat(policy.classify("STORAGE_SOURCE_NOT_STABLE"))
            .isEqualTo(new StorageObjectificationQueuePolicy.FailureDecision(
                "SOURCE_CHANGED", "AUTO_RETRY"));
    }

    @Test
    void preventsGovernanceFailuresFromManualQueueRetry() {
        assertThat(policy.canManuallyRetry("AUTO_RETRY")).isTrue();
        assertThat(policy.canManuallyRetry("MANUAL_RETRY")).isTrue();
        assertThat(policy.canManuallyRetry("GOVERNANCE_REQUIRED")).isFalse();
    }
}
