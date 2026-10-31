package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class StorageObjectificationQueuePolicyTest {

    @Test
    void recoveredContentSafetyHasStableRetryAndQuarantineSemantics() {
        var policy=new StorageObjectificationQueuePolicy();
        assertThat(policy.classify("STORAGE_CONTENT_SCANNER_UNAVAILABLE").retryDisposition()).isEqualTo("AUTO_RETRY");
        assertThat(policy.classify("STORAGE_CONTENT_SOURCE_CHANGED").retryDisposition()).isEqualTo("WAIT_SOURCE_STABILITY");
        assertThat(policy.classify("STORAGE_CONTENT_SAFETY_REJECTED").retryDisposition()).isEqualTo("GOVERNANCE_REQUIRED");
        assertThat(policy.classify("STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED").retryDisposition()).isEqualTo("GOVERNANCE_REQUIRED");
        var coverage=policy.classify("STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
        assertThat(coverage.failureCategory()).isEqualTo("SAFETY_LIMIT");
        assertThat(policy.canManuallyRetry(coverage.retryDisposition())).isFalse();
    }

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
                "SOURCE_CHANGED", "WAIT_SOURCE_STABILITY"));
        assertThat(policy.classify("STORAGE_SOURCE_NOT_STABLE"))
            .isEqualTo(new StorageObjectificationQueuePolicy.FailureDecision(
                "SOURCE_CHANGED", "WAIT_SOURCE_STABILITY"));
    }

    @Test
    void preventsGovernanceFailuresFromManualQueueRetry() {
        assertThat(policy.canManuallyRetry("AUTO_RETRY")).isTrue();
        assertThat(policy.canManuallyRetry("RECLASSIFY_AND_RETRY")).isTrue();
        assertThat(policy.canManuallyRetry("GOVERNANCE_REQUIRED")).isFalse();
    }

    @Test
    void coversEveryD1FailureDisposition() {
        assertThat(policy.classify("STORAGE_MIGRATION_UPLOAD_FAILED").retryDisposition())
            .isEqualTo("AUTO_RETRY");
        assertThat(policy.classify("UNCLASSIFIED").retryDisposition())
            .isEqualTo("RECLASSIFY_AND_RETRY");
        assertThat(policy.classify("STORAGE_SOURCE_SNAPSHOT_CHANGED").retryDisposition())
            .isEqualTo("WAIT_SOURCE_STABILITY");
        assertThat(policy.classify("SOURCE_MISSING").retryDisposition())
            .isEqualTo("GOVERNANCE_REQUIRED");
        assertThat(policy.classify("STORAGE_OBJECT_MISSING").retryDisposition())
            .isEqualTo("OBJECT_REPAIR_REQUIRED");
        assertThat(policy.classify("PROJECT_OBJECTIFICATION_CIRCUIT_OPEN").retryDisposition())
            .isEqualTo("PROJECT_CIRCUIT_OPEN");
        assertThat(policy.classify("NAS_MOUNT_UNAVAILABLE").retryDisposition())
            .isEqualTo("GLOBAL_PAUSED");
    }

    @Test
    void stableReobservationUsesImmutableSnapshotInsteadOfBindingRowVersion() throws Exception {
        String serviceSource = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/datasteward/storage/"
                + "StorageMigrationApplicationService.java"));

        assertThat(serviceSource)
            .doesNotContain("binding.row_version = i.source_snapshot_row_version")
            .doesNotContain("binding.row_version = item.source_snapshot_row_version")
            .doesNotContain("binding.row_version = :rowVersion")
            .contains("LOWER(binding.checksum) = LOWER(i.checksum)")
            .contains("LOWER(binding.checksum) = LOWER(item.checksum)")
            .contains("LOWER(binding.checksum) = LOWER(:checksum)");
    }

    @Test
    void stableSourceWithoutPersistedChecksumUsesVerifiedUploadBootstrap() throws Exception {
        String serviceSource = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/datasteward/storage/"
                + "StorageMigrationApplicationService.java"));

        assertThat(serviceSource)
            .contains(":checksum IS NULL")
            .contains("binding.checksum IS NULL OR binding.checksum = ''")
            .contains("STORAGE_SOURCE_SNAPSHOT_CHECKSUM_INVALID");
    }

    @Test
    void successfulObjectificationClosesItsGeneratedQualityItems() throws Exception {
        String storageSource = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java"));

        assertThat(storageSource)
            .contains("UPDATE data_file_source_governance_items")
            .contains("governance_status = 'RESOLVED'")
            .contains("LEFT(evidence_kind, 16) = 'OBJECTIFICATION_'");
    }

    @Test
    void autopilotStatusShortCircuitsTheExpensiveCandidateJoin() throws Exception {
        String serviceSource = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/datasteward/storage/"
                + "StorageMigrationApplicationService.java"));

        int guard = serviceSource.indexOf(
            "if (!hasPotentialAutopilotCandidates(userId))");
        int candidateQuery = serviceSource.indexOf(
            "SELECT STRAIGHT_JOIN f.project_id", guard);

        assertThat(guard).isGreaterThanOrEqualTo(0);
        assertThat(candidateQuery).isGreaterThan(guard);
        assertThat(serviceSource)
            .contains("FORCE INDEX (idx_file_source_binding_stability)")
            .contains("preflight intentionally broad")
            .contains("return Boolean.TRUE.equals(present)");
    }
}
