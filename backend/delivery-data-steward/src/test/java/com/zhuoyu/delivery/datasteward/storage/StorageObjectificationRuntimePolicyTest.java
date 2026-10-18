package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class StorageObjectificationRuntimePolicyTest {

    private final StorageObjectificationRuntimePolicy policy =
        new StorageObjectificationRuntimePolicy();

    @Test
    void derivesStoppedPausedBlockedDegradedAndRunningStates() {
        assertThat(policy.effectiveStatus("STOPPED", true, true, true, true, false))
            .isEqualTo("STOPPED");
        assertThat(policy.effectiveStatus("PAUSED", true, true, true, true, false))
            .isEqualTo("PAUSED");
        assertThat(policy.effectiveStatus("PAUSED", true, true, false, true, false))
            .isEqualTo("BLOCKED");
        assertThat(policy.effectiveStatus("RUNNING", true, false, true, true, false))
            .isEqualTo("BLOCKED");
        assertThat(policy.effectiveStatus("RUNNING", true, true, true, true, true))
            .isEqualTo("DEGRADED");
        assertThat(policy.effectiveStatus("RUNNING", true, true, true, true, false))
            .isEqualTo("RUNNING");
    }

    @Test
    void followsApprovedCandidatePriority() {
        Instant now = Instant.parse("2026-07-23T06:00:00Z");

        assertThat(policy.candidatePriority(true, "txt", now.minusSeconds(99_999), now)).isEqualTo(1);
        assertThat(policy.candidatePriority(false, "rvt", now.minusSeconds(99_999), now)).isEqualTo(2);
        assertThat(policy.candidatePriority(false, "pdf", now.minusSeconds(99_999), now)).isEqualTo(3);
        assertThat(policy.candidatePriority(false, "txt", now.minusSeconds(60), now)).isEqualTo(4);
        assertThat(policy.candidatePriority(false, "txt", now.minusSeconds(8 * 86_400L), now)).isEqualTo(5);
    }

    @Test
    void schedulesFileLevelCandidatesWithoutLettingSiblingGovernanceBlockTheProject() {
        assertThat(policy.projectStatus(null, false, 12, 99, 4, 28))
            .isEqualTo("READY");
        assertThat(policy.projectStatus("RUNNING", false, 12, 99, 4, 28))
            .isEqualTo("PROCESSING");
        assertThat(policy.projectStatus("PAUSED", false, 12, 99, 4, 28))
            .isEqualTo("PAUSED");
        assertThat(policy.projectStatus(null, true, 12, 99, 4, 28))
            .isEqualTo("CIRCUIT_OPEN");
        assertThat(policy.projectStatus(null, false, 0, 99, 4, 28))
            .isEqualTo("GOVERNANCE_REQUIRED");
        assertThat(policy.projectStatus(null, false, 0, 0, 0, 0))
            .isEqualTo("COMPLETED");
        assertThat(policy.projectStatus(null, false, 0, 99, 0, 0))
            .isEqualTo("WAITING_FOR_SCAN");
    }

    @Test
    void estimatesRemainingTimeOnlyWhenThroughputExists() {
        assertThat(policy.estimatedRemainingSeconds(0, 0)).isZero();
        assertThat(policy.estimatedRemainingSeconds(1_000, 0)).isNull();
        assertThat(policy.estimatedRemainingSeconds(1_001, 100)).isEqualTo(11);
    }

    @Test
    void mapsOperationalFailuresToActionableAdvice() {
        assertThat(policy.recommendedAction("OBJECT_STORE_NOT_READY", null))
            .contains("MinIO");
        assertThat(policy.recommendedAction(null, "SOURCE_UNREADABLE"))
            .contains("台账治理");
        assertThat(policy.recommendedAction("NO_EXECUTABLE_CANDIDATE", null))
            .contains("NAS 巡检");
    }
}
