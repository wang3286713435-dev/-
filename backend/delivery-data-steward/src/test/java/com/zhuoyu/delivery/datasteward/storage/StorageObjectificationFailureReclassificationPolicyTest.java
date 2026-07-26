package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StorageObjectificationFailureReclassificationPolicyTest {

    private final StorageObjectificationFailureReclassificationPolicy policy =
        new StorageObjectificationFailureReclassificationPolicy();

    @Test
    void reclassifiesStableHistoricalAndTemporaryFailuresForSafeRetry() {
        assertThat(policy.classify(eligible("UNCLASSIFIED")).disposition())
            .isEqualTo("RECLASSIFY_AND_RETRY");
        assertThat(policy.classify(eligible("STORAGE_MIGRATION_UPLOAD_FAILED")).disposition())
            .isEqualTo("AUTO_RETRY");
    }

    @Test
    void missingSourceRemainsGovernanceInsteadOfPretendingToBeRetryable() {
        StorageObjectificationFailureReclassificationPolicy.Evidence evidence =
            evidence("UNCLASSIFIED", false, false, false, true, true, true,
                false, false, false, false, false, false);

        StorageObjectificationFailureReclassificationPolicy.Decision decision =
            policy.classify(evidence);

        assertThat(decision.disposition()).isEqualTo("GOVERNANCE_REQUIRED");
        assertThat(decision.retryEligible()).isFalse();
    }

    @Test
    void unstableOrStaleSnapshotWaitsForTwoStableObservations() {
        StorageObjectificationFailureReclassificationPolicy.Evidence evidence =
            evidence("STORAGE_SOURCE_SNAPSHOT_CHANGED", false, false, false,
                true, true, true, true, true, false, false, false, true);

        assertThat(policy.classify(evidence).disposition())
            .isEqualTo("WAIT_SOURCE_STABILITY");
    }

    @Test
    void fullShaProjectAndLifecycleGatesFailClosed() {
        assertThat(policy.classify(evidence(
            "UNCLASSIFIED", false, false, false,
            false, true, true, true, true, true, true, true, true
        )).disposition()).isEqualTo("GOVERNANCE_REQUIRED");
        assertThat(policy.classify(evidence(
            "UNCLASSIFIED", false, false, false,
            true, false, true, true, true, true, true, true, true
        )).disposition()).isEqualTo("GOVERNANCE_REQUIRED");
        assertThat(policy.classify(evidence(
            "UNCLASSIFIED", false, false, false,
            true, true, true, true, true, true, true, true, false
        )).disposition()).isEqualTo("GOVERNANCE_REQUIRED");
    }

    @Test
    void circuitGlobalPauseAndObjectRepairOverrideSourceRetry() {
        assertThat(policy.classify(evidence(
            "UNCLASSIFIED", true, false, false,
            false, false, false, false, false, false, false, false, false
        )).disposition()).isEqualTo("GLOBAL_PAUSED");
        assertThat(policy.classify(evidence(
            "UNCLASSIFIED", false, true, false,
            true, true, true, true, true, true, true, true, true
        )).disposition()).isEqualTo("PROJECT_CIRCUIT_OPEN");
        assertThat(policy.classify(evidence(
            "UNCLASSIFIED", false, false, true,
            true, true, true, true, true, true, true, true, true
        )).disposition()).isEqualTo("OBJECT_REPAIR_REQUIRED");
    }

    private StorageObjectificationFailureReclassificationPolicy.Evidence eligible(
        String failureCode
    ) {
        return evidence(
            failureCode, false, false, false,
            true, true, true, true, true, true, true, true, true);
    }

    private StorageObjectificationFailureReclassificationPolicy.Evidence evidence(
        String failureCode,
        boolean globalPaused,
        boolean projectCircuitOpen,
        boolean objectRepairRequired,
        boolean sameProject,
        boolean lifecycleActive,
        boolean uniqueActiveBinding,
        boolean sourceReadable,
        boolean sizeMatches,
        boolean mtimeMatches,
        boolean stableObservation,
        boolean snapshotMatches,
        boolean fullShaMatches
    ) {
        return new StorageObjectificationFailureReclassificationPolicy.Evidence(
            failureCode,
            globalPaused,
            projectCircuitOpen,
            objectRepairRequired,
            sameProject,
            lifecycleActive,
            uniqueActiveBinding,
            sourceReadable,
            sizeMatches,
            mtimeMatches,
            stableObservation,
            snapshotMatches,
            false,
            fullShaMatches);
    }
}
