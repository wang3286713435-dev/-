package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import java.util.Locale;
import java.util.Set;

final class StorageHighConfidenceSourceGovernancePolicy {

    private static final Set<String> INACTIVE_LIFECYCLE = Set.of(
        "ARCHIVED", "DELETE_REQUESTED", "DELETED", "PENDING_DELETE", "QUARANTINED");

    Decision relocation(RelocationFacts facts) {
        if (facts == null) {
            return blocked("EVIDENCE_MISSING");
        }
        if (!facts.completeSuccessfulScans()) {
            return blocked("SCAN_INCOMPLETE");
        }
        if (facts.distinctStableScans() < 2) {
            return blocked("STABILITY_NOT_PROVEN");
        }
        if (!facts.fullSha256() || !facts.checksumMatches()) {
            return blocked("FULL_SHA256_MISMATCH");
        }
        if (!facts.sameProject()) {
            return blocked("PROJECT_MISMATCH");
        }
        if (!facts.lifecycleActive()) {
            return blocked("LIFECYCLE_CONFLICT");
        }
        if (!facts.uniqueCandidate()) {
            return blocked("CANDIDATE_NOT_UNIQUE");
        }
        if (!facts.oldSourceMissing()) {
            return blocked("OLD_SOURCE_STILL_ACTIVE");
        }
        if (!facts.currentSnapshotMatches()) {
            return blocked("EVIDENCE_STALE");
        }
        if (facts.activePathCount() != 1 || facts.newPathConflict()) {
            return blocked("ACTIVE_PATH_CONFLICT");
        }
        return new Decision(true, "HIGH_CONFIDENCE_RELOCATION");
    }

    Decision softRetirement(SoftRetirementFacts facts) {
        if (facts == null) {
            return blocked("EVIDENCE_MISSING");
        }
        if (!facts.completeSuccessfulScans() || facts.distinctStableScans() < 2) {
            return blocked("SCAN_INCOMPLETE");
        }
        if (!facts.fullSha256() || !facts.checksumMatches()) {
            return blocked("FULL_SHA256_MISMATCH");
        }
        if (!facts.sameProject()) {
            return blocked("PROJECT_MISMATCH");
        }
        if (!facts.sourceMissingConfirmed()) {
            return blocked("SOURCE_MISSING_NOT_CONFIRMED");
        }
        if (facts.businessReferenceCount() != 0) {
            return blocked("BUSINESS_REFERENCE_CONFLICT");
        }
        if (facts.visibleMatchingPathCount() != 1) {
            return blocked("ACTIVE_PATH_CONFLICT");
        }
        if (!facts.candidateActive() || !facts.currentSnapshotMatches()) {
            return blocked("EVIDENCE_STALE");
        }
        return new Decision(true, "SOFT_RETIREMENT_CONFIRMED");
    }

    Decision staleLedgerRetirement(StaleLedgerRetirementFacts facts) {
        if (facts == null) {
            return blocked("EVIDENCE_MISSING");
        }
        if (!facts.completeProjectMappingsTwice()) {
            return blocked("SCAN_INCOMPLETE");
        }
        if (!facts.sourceMissingConfirmed()) {
            return blocked("SOURCE_MISSING_NOT_CONFIRMED");
        }
        if (facts.businessReferenceCount() != 0) {
            return blocked("BUSINESS_REFERENCE_CONFLICT");
        }
        if (!facts.lifecycleActive()) {
            return blocked("LIFECYCLE_CONFLICT");
        }
        if (facts.sourceBindingCount() != 1) {
            return blocked("SOURCE_BINDING_CONFLICT");
        }
        if (facts.sourceRecovered()) {
            return blocked("SOURCE_RECOVERED");
        }
        if (!facts.evidenceCurrent()) {
            return blocked("EVIDENCE_STALE");
        }
        if (facts.pendingRelocationCandidate()) {
            return blocked("RELOCATION_CANDIDATE_PENDING");
        }
        if (facts.replacementCandidateCount() > 1) {
            return blocked("REPLACEMENT_CANDIDATE_AMBIGUOUS");
        }
        return new Decision(true, "STALE_UNREFERENCED_LEDGER");
    }

    boolean lifecycleActive(String status) {
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return !INACTIVE_LIFECYCLE.contains(normalized);
    }

    private Decision blocked(String reason) {
        return new Decision(false, reason);
    }

    record RelocationFacts(
        boolean completeSuccessfulScans,
        int distinctStableScans,
        boolean fullSha256,
        boolean checksumMatches,
        boolean sameProject,
        boolean lifecycleActive,
        boolean uniqueCandidate,
        boolean oldSourceMissing,
        boolean currentSnapshotMatches,
        int activePathCount,
        boolean newPathConflict
    ) {
    }

    record SoftRetirementFacts(
        boolean completeSuccessfulScans,
        int distinctStableScans,
        boolean fullSha256,
        boolean checksumMatches,
        boolean sameProject,
        boolean sourceMissingConfirmed,
        long businessReferenceCount,
        int visibleMatchingPathCount,
        boolean candidateActive,
        boolean currentSnapshotMatches
    ) {
    }

    record StaleLedgerRetirementFacts(
        boolean completeProjectMappingsTwice,
        boolean sourceMissingConfirmed,
        long activeObjectVersionCount,
        long businessReferenceCount,
        boolean lifecycleActive,
        int sourceBindingCount,
        boolean sourceRecovered,
        boolean evidenceCurrent,
        long replacementCandidateCount,
        boolean pendingRelocationCandidate
    ) {
    }

    record Decision(boolean allowed, String reason) {
    }
}
