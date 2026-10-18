package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StorageObjectificationAutopilotPolicyTest {

    private static final long TWO_GIB = 2L * 1024L * 1024L * 1024L;

    private final StorageObjectificationAutopilotPolicy policy =
        new StorageObjectificationAutopilotPolicy();

    @Test
    void acceptsOnlyStableReadableNasOnlyLedgerRows() {
        StorageObjectificationAutopilotPolicy.CandidateDecision decision = policy.evaluate(
            candidate("SOURCE_ACTIVE", true, false, false, false, true, 1024L)
        );

        assertThat(decision.eligible()).isTrue();
        assertThat(decision.reason()).isEqualTo("AUTO_ENQUEUE_ELIGIBLE");
    }

    @Test
    void blocksUnreadableMissingRelocatedAndRetiredSourceStates() {
        for (String sourceState : new String[] {
            "SOURCE_UNREADABLE",
            "SOURCE_MISSING_PENDING",
            "SOURCE_MISSING_CONFIRMED",
            "SOURCE_RELOCATED_CANDIDATE",
            "SOURCE_RETIRED"
        }) {
            assertThat(policy.evaluate(
                candidate(sourceState, true, false, false, false, true, 1024L)
            )).isEqualTo(new StorageObjectificationAutopilotPolicy.CandidateDecision(
                false, "SOURCE_NOT_ACTIVE"));
        }
    }

    @Test
    void blocksExistingObjectsGovernanceAmbiguityAndUnstableScanEvidence() {
        assertThat(policy.evaluate(candidate("SOURCE_ACTIVE", true, true, false, false, true, 1024L)).reason())
            .isEqualTo("ACTIVE_OBJECT_VERSION_EXISTS");
        assertThat(policy.evaluate(candidate("SOURCE_ACTIVE", true, false, true, false, true, 1024L)).reason())
            .isEqualTo("TERMINAL_GOVERNANCE_FAILURE");
        assertThat(policy.evaluate(candidate("SOURCE_ACTIVE", true, false, false, true, true, 1024L)).reason())
            .isEqualTo("AMBIGUOUS_GOVERNANCE_ITEM");
        assertThat(policy.evaluate(candidate("SOURCE_ACTIVE", true, false, false, false, false, 1024L)).reason())
            .isEqualTo("SCAN_EVIDENCE_UNSTABLE");
    }

    @Test
    void blocksIncompleteOrUngatedScanEvidence() {
        assertThat(policy.evaluate(new StorageObjectificationAutopilotPolicy.CandidateFacts(
            true, true, "SOURCE_ACTIVE", true, false, false, false, false,
            true, false, true, 1024L, TWO_GIB
        )).reason()).isEqualTo("SCAN_EVIDENCE_INCOMPLETE");
        assertThat(policy.evaluate(new StorageObjectificationAutopilotPolicy.CandidateFacts(
            true, true, "SOURCE_ACTIVE", true, false, false, false, false,
            true, true, false, 1024L, TWO_GIB
        )).reason()).isEqualTo("SOURCE_STATE_GATE_NOT_APPLIED");
    }

    @Test
    void blocksArchivedDeletedNonNasOnlyAndOversizedRows() {
        assertThat(policy.evaluate(candidate("SOURCE_ACTIVE", false, false, false, false, true, 1024L)).reason())
            .isEqualTo("PROJECT_ARCHIVED");
        assertThat(policy.evaluate(new StorageObjectificationAutopilotPolicy.CandidateFacts(
            false, true, "SOURCE_ACTIVE", true, false, false, false, false,
            true, true, true, 1024L, TWO_GIB
        )).reason()).isEqualTo("LEDGER_INACTIVE");
        assertThat(policy.evaluate(new StorageObjectificationAutopilotPolicy.CandidateFacts(
            true, true, "SOURCE_ACTIVE", false, false, false, false, false,
            true, true, true, 1024L, TWO_GIB
        )).reason()).isEqualTo("NOT_NAS_ONLY");
        assertThat(policy.evaluate(candidate("SOURCE_ACTIVE", true, false, false, false, true, TWO_GIB + 1)).reason())
            .isEqualTo("FILE_SIZE_LIMIT_EXCEEDED");
    }

    @Test
    void allowsStableContentRefreshWithAnActiveObjectVersion() {
        StorageObjectificationAutopilotPolicy.CandidateFacts facts =
            new StorageObjectificationAutopilotPolicy.CandidateFacts(
                true, true, "SOURCE_ACTIVE", false, true, true, false, false,
                true, true, true, 1024L, TWO_GIB);

        assertThat(policy.evaluate(facts))
            .isEqualTo(new StorageObjectificationAutopilotPolicy.CandidateDecision(
                true, "AUTO_ENQUEUE_ELIGIBLE"));
    }

    private StorageObjectificationAutopilotPolicy.CandidateFacts candidate(
        String sourceState,
        boolean projectActive,
        boolean activeObjectVersion,
        boolean terminalGovernanceFailure,
        boolean ambiguousGovernanceItem,
        boolean stableScanEvidence,
        long sizeBytes
    ) {
        return new StorageObjectificationAutopilotPolicy.CandidateFacts(
            true,
            projectActive,
            sourceState,
            true,
            activeObjectVersion,
            false,
            terminalGovernanceFailure,
            ambiguousGovernanceItem,
            stableScanEvidence,
            true,
            true,
            sizeBytes,
            TWO_GIB
        );
    }
}
