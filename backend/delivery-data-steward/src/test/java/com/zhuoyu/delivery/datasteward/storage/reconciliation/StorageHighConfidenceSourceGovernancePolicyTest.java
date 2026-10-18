package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StorageHighConfidenceSourceGovernancePolicyTest {

    private final StorageHighConfidenceSourceGovernancePolicy policy =
        new StorageHighConfidenceSourceGovernancePolicy();

    @Test
    void relocationRequiresCompleteEquivalentProjectLocalEvidence() {
        var allowed = policy.relocation(relocationFacts());

        assertThat(allowed.allowed()).isTrue();
        assertThat(allowed.reason()).isEqualTo("HIGH_CONFIDENCE_RELOCATION");

        assertThat(policy.relocation(new StorageHighConfidenceSourceGovernancePolicy.RelocationFacts(
            true, 1, true, true, true, true, true, true, true, 1, false
        )).reason()).isEqualTo("STABILITY_NOT_PROVEN");
        assertThat(policy.relocation(new StorageHighConfidenceSourceGovernancePolicy.RelocationFacts(
            true, 2, true, true, false, true, true, true, true, 1, false
        )).reason()).isEqualTo("PROJECT_MISMATCH");
        assertThat(policy.relocation(new StorageHighConfidenceSourceGovernancePolicy.RelocationFacts(
            true, 2, true, true, true, true, true, true, true, 2, false
        )).reason()).isEqualTo("ACTIVE_PATH_CONFLICT");
    }

    @Test
    void softRetirementRejectsReferencesAndMultipleVisiblePaths() {
        assertThat(policy.softRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.SoftRetirementFacts(
                true, 2, true, true, true, true, 0, 1, true, true
            )).allowed()).isTrue();
        assertThat(policy.softRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.SoftRetirementFacts(
                true, 2, true, true, true, true, 1, 1, true, true
            )).reason()).isEqualTo("BUSINESS_REFERENCE_CONFLICT");
        assertThat(policy.softRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.SoftRetirementFacts(
                true, 2, true, true, true, true, 0, 2, true, true
            )).reason()).isEqualTo("ACTIVE_PATH_CONFLICT");
    }

    @Test
    void staleUnreferencedLedgerRetirementAllowsRetainedObjectAfterTwoCompleteScans() {
        var allowed = policy.staleLedgerRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.StaleLedgerRetirementFacts(
                true, true, 1, 0, true, 1, false, true, 1, false));

        assertThat(allowed.allowed()).isTrue();
        assertThat(allowed.reason()).isEqualTo("STALE_UNREFERENCED_LEDGER");
        assertThat(policy.staleLedgerRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.StaleLedgerRetirementFacts(
                false, true, 1, 0, true, 1, false, true, 1, false
            )).reason()).isEqualTo("SCAN_INCOMPLETE");
        assertThat(policy.staleLedgerRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.StaleLedgerRetirementFacts(
                true, true, 1, 1, true, 1, false, true, 1, false
            )).reason()).isEqualTo("BUSINESS_REFERENCE_CONFLICT");
        assertThat(policy.staleLedgerRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.StaleLedgerRetirementFacts(
                true, true, 1, 0, true, 1, true, true, 1, false
            )).reason()).isEqualTo("SOURCE_RECOVERED");
        assertThat(policy.staleLedgerRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.StaleLedgerRetirementFacts(
                true, true, 1, 0, true, 1, false, true, 2, false
            )).reason()).isEqualTo("REPLACEMENT_CANDIDATE_AMBIGUOUS");
        assertThat(policy.staleLedgerRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.StaleLedgerRetirementFacts(
                true, true, 1, 0, true, 1, false, true, 1, true
            )).reason()).isEqualTo("RELOCATION_CANDIDATE_PENDING");
    }

    private StorageHighConfidenceSourceGovernancePolicy.RelocationFacts relocationFacts() {
        return new StorageHighConfidenceSourceGovernancePolicy.RelocationFacts(
            true,
            2,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            1,
            false);
    }
}
